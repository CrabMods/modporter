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

class Neo2612InventoryTicksTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun pass(root: Path, api: Path, mixins: Neo2612GeneratedMixins): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(root)
    }
    private val original = """
        package example;
        import net.minecraft.world.item.*;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.entity.Entity;
        public class SourceItem extends Item {
            @Override public void inventoryTick(ItemStack stack, Level level, Entity owner, int slot, boolean selected) {
                super.inventoryTick(first(stack), second(level), third(owner), fourth(slot), fifth(selected));
                probe.Trace.tick(stack, level, owner, slot, selected);
            }
            private ItemStack first(ItemStack v) { probe.Trace.arg("s"); return v; }
            private Level second(Level v) { probe.Trace.arg("l"); return v; }
            private Entity third(Entity v) { probe.Trace.arg("e"); return v; }
            private int fourth(int v) { probe.Trace.arg("i"); return v; }
            private boolean fifth(boolean v) { probe.Trace.arg("b"); return v; }
        }
    """.trimIndent()

    @Test fun `source callback survives both sides all 41 slots dynamic selection and equipment without duplicate callbacks`() {
        val root = temp.resolve("project").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val source = put(root, "src/main/java/example/SourceItem.java", original)
        val api = temp.resolve("source-api")
        files(false).forEach { (name, text) -> put(api, name, text) }
        val mixins = Neo2612GeneratedMixins()
        val result = pass(root, api, mixins)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val after = source.readText()
        assertTrue(after.contains("implements com.modporter.generated.example.v2612.items.LegacyInventoryTick"), after)
        assertTrue(after.contains("void modporterInventoryTick(ItemStack stack, Level level, Entity owner, int slot, boolean selected)"), after)
        assertTrue(after.contains("LegacyInventoryTicks.emptySuper(first(stack), second(level), third(owner), fourth(slot), fifth(selected))"), after)
        assertEquals(setOf("LegacyInventoryTickMixin", "LegacyEquipmentTickMixin"), mixins.registered(root).map { it.name }.toSet())
        assertTrue(result.notes.any { "both logical sides" in it.text })
        val old = compileAndRun(false, listOf(original))
        val generated = java.nio.file.Files.walk(root.resolve("src/main/java/com/modporter/generated/example/v2612")).use { paths ->
            paths.filter { it.isRegularFile() && it.extension == "java" }.map { it.readText() }.toList()
        }
        val target = compileAndRun(true, listOf(after) + generated)
        assertEquals(old, target)
        assertTrue(target.contains("CLIENT:tick:4:4:true:CLIENT"), target)
        assertTrue(target.contains("SERVER:tick:4:4:true:SERVER"), target)
        assertTrue(target.contains("tick:999:36:false:"), target)
        assertFalse(target.contains("tick:41:41:"), target)
        assertFalse(target.contains("tick:42:42:"), target)
        assertTrue(target.endsWith("NPC:[]:5"), target)
    }

    @Test fun `compact generic and existing interface headers retain legal printed source`() {
        val headers = listOf("public class SourceItem extends Item{", "public class SourceItem<T> extends Item{",
            "public class SourceItem extends Item implements java.io.Serializable{")
        for ((index, header) in headers.withIndex()) {
            val root = temp.resolve("header-$index").createDirectories()
            put(root, "gradle.properties", "mod_id=example\n")
            val api = temp.resolve("header-api-$index")
            files(false).forEach { (name, text) -> put(api, name, text) }
            val file = put(root, "src/main/java/example/SourceItem.java", original.replace("public class SourceItem extends Item {", header))
            val result = pass(root, api, Neo2612GeneratedMixins())
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val parsed = com.github.javaparser.JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
                .parse(file.readText()).result.orElseThrow()
            assertTrue(parsed.getClassByName("SourceItem").orElseThrow().implementedTypes.any {
                it.nameWithScope == "com.modporter.generated.example.v2612.items.LegacyInventoryTick"
            }, file.readText())
        }
    }

    @Test fun `unproven vanilla super implementations refuse all edits`() {
        val root = temp.resolve("unsupported").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("unsupported-api")
        files(false).forEach { (name, text) -> put(api, name, text) }
        put(api, "net/minecraft/world/item/MapItem.java", """
            package net.minecraft.world.item;
            public class MapItem extends Item {
                @Override public void inventoryTick(ItemStack stack, net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity entity, int slot, boolean selected) {}
            }
        """)
        val file = put(root, "src/main/java/example/SourceItem.java", original.replace("extends Item", "extends MapItem"))
        val before = file.readText()
        val result = pass(root, api, Neo2612GeneratedMixins())
        assertTrue(result.errors.any { "no source-bound legacy owner" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
        assertFalse(root.resolve("src/main/java/com/modporter/generated").exists())
    }

    @Test fun `virtual Item inventoryTick dispatch routes both migrated legacy items and vanilla items cleanly`() {
        val root = temp.resolve("virtual-dispatch").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val source = put(root, "src/main/java/example/SourceItem.java", original)
        val container = put(root, "src/main/java/example/BackpackTick.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            public class BackpackTick {
                public static void tickContained(ItemStack inStack, Level level, Entity entity, int slot) {
                    inStack.getItem().inventoryTick(inStack, level, entity, slot, false);
                }
            }
        """)
        val api = temp.resolve("virtual-api")
        files(false).forEach { (name, text) -> put(api, name, text) }
        val mixins = Neo2612GeneratedMixins()
        val result = pass(root, api, mixins)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val afterContainer = container.readText()
        assertTrue(afterContainer.contains("LegacyInventoryTicks.invoke(inStack.getItem(), inStack, level, entity, slot, false)"), afterContainer)
        val generated = java.nio.file.Files.walk(root.resolve("src/main/java/com/modporter/generated/example/v2612")).use { paths ->
            paths.filter { it.isRegularFile() && it.extension == "java" }.map { it.readText() }.toList()
        }
        val old = compileAndRun(false, listOf(original, """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            public class BackpackTick {
                public static void tickContained(ItemStack inStack, Level level, Entity entity, int slot) {
                    inStack.getItem().inventoryTick(inStack, level, entity, slot, false);
                }
            }
        """.trimIndent()))
        val target = compileAndRun(true, listOf(source.readText(), afterContainer) + generated)
        assertEquals(old, target)
    }

    private fun compileAndRun(target: Boolean, sources: List<String>): String {
        val root = temp.resolve(if (target) "target-compiled" else "source-compiled").createDirectories()
        val inputs = files(target).map { (name, text) -> put(root, name, text).toString() }.toMutableList()
        for (text in sources) {
            val pkg = Regex("package ([\\w.]+);").find(text)!!.groupValues[1]
            val name = Regex("public (?:abstract |final )?(?:class|interface) (\\w+)").find(text)!!.groupValues[1]
            inputs += put(root, pkg.replace('.', '/') + "/$name.java", text).toString()
        }
        val classes = root.resolve("classes").createDirectories()
        val errors = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, errors, errors,
            *(listOf("-proc:none", "-d", classes.toString()) + inputs).toTypedArray()), errors.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader -> loader.loadClass("probe.Driver").getMethod("run").invoke(null) as String }
    }

    private fun files(target: Boolean): Map<String, String> = buildMap {
        put("net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level { public final String side = \"CLIENT\"; public String side() { return side; } }")
        put("net/minecraft/server/level/ServerLevel.java", "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level { public String side() { return \"SERVER\"; } }")
        put("net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { public final net.minecraft.world.level.Level level; public Entity(net.minecraft.world.level.Level level) { this.level=level; } public net.minecraft.world.level.Level level() { return level; } }")
        put("net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity { public Inventory inventory; public Player(net.minecraft.world.level.Level level) { super(level); inventory=new Inventory(this); } }")
        put("net/minecraft/world/entity/EquipmentSlot.java", "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND, FEET, LEGS, CHEST, HEAD, OFFHAND, BODY, SADDLE }")
        val itemMethod = if (target) "public void inventoryTick(ItemStack stack, net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.Entity owner, net.minecraft.world.entity.EquipmentSlot slot) {}"
            else "public void inventoryTick(ItemStack stack, net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity owner, int slot, boolean selected) {}"
        put("net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item { $itemMethod }")
        val control = if (target) "@Override public void inventoryTick(ItemStack stack, net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.Entity owner, net.minecraft.world.entity.EquipmentSlot slot) { probe.Trace.control(stack); }"
            else "@Override public void inventoryTick(ItemStack stack, net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity owner, int slot, boolean selected) { if(level instanceof net.minecraft.server.level.ServerLevel) probe.Trace.control(stack); }"
        put("net/minecraft/world/item/ControlItem.java", "package net.minecraft.world.item; public class ControlItem extends Item { $control }")
        val stackTick = if (target) "public void inventoryTick(net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity owner, net.minecraft.world.entity.EquipmentSlot slot) { if(pop>0)pop--; if(level instanceof net.minecraft.server.level.ServerLevel server) item.inventoryTick(this,server,owner,slot); }"
            else "public void inventoryTick(net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity owner, int slot, boolean selected) { if(pop>0)pop--; item.inventoryTick(this,level,owner,slot,selected); }"
        put("net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public final Item item; public final int id; private int pop;
                public ItemStack(Item item,int id,int pop) { this.item=item;this.id=id;this.pop=pop; }
                public Item getItem() { return item; } public int getPopTime() { return pop; } public void setPopTime(int value) { pop=value; }
                public boolean isEmpty() { return item==null; }
                $stackTick
            }
        """)
        val base = if (target) "extends com.modporter.generated.example.v2612.mixin.LegacyInventoryTickMixin" else ""
        val playerField = if (target) "" else "public net.minecraft.world.entity.player.Player player;"
        val tick = if (target) """
            for(int i=0;i<36;i++) { var stack=slots[i]; if(!stack.isEmpty()) probe.Driver.main(this,stack,player.level(),player,i==selected?net.minecraft.world.entity.EquipmentSlot.MAINHAND:null,i); }
            probe.Driver.tail(this);
        """ else "for(int i=0;i<41;i++) { var stack=slots[i]; if(!stack.isEmpty()) stack.inventoryTick(player.level(),player,i,i==selected); }"
        put("net/minecraft/world/entity/player/Inventory.java", """
            package net.minecraft.world.entity.player;
            public class Inventory $base {
                $playerField
                public final net.minecraft.world.item.ItemStack[] slots=new net.minecraft.world.item.ItemStack[43]; public int selected;
                public Inventory(Player player) { this.player=player; }
                public net.minecraft.world.item.ItemStack getItem(int index) { return slots[index]; }
                public void tick() { $tick }
            }
        """)
        put("net/minecraft/world/entity/EntityEquipment.java", "package net.minecraft.world.entity; public class EntityEquipment {}")
        put("probe/Trace.java", """
            package probe;
            public class Trace {
                public static final java.util.List<String> events=new java.util.ArrayList<>();
                public static void arg(String value) { events.add(value); }
                public static void control(net.minecraft.world.item.ItemStack stack) { events.add("vanilla:"+stack.id); }
                public static void tick(net.minecraft.world.item.ItemStack stack,net.minecraft.world.level.Level level,net.minecraft.world.entity.Entity owner,int slot,boolean selected) {
                    events.add(level.side()+":tick:"+stack.id+":"+slot+":"+selected+":"+level.side()+":"+stack.getPopTime());
                    if(owner instanceof net.minecraft.world.entity.player.Player player) {
                        if(slot==1) player.inventory.selected=4;
                        if(slot==3) player.inventory.slots[36]=new net.minecraft.world.item.ItemStack(new example.SourceItem(),999,5);
                    }
                }
            }
        """)
        if (target) {
            put("com/llamalad7/mixinextras/injector/wrapoperation/Operation.java", "package com.llamalad7.mixinextras.injector.wrapoperation; public interface Operation<T> { T call(Object... args); }")
            put("com/llamalad7/mixinextras/injector/wrapoperation/WrapOperation.java", "package com.llamalad7.mixinextras.injector.wrapoperation; public @interface WrapOperation { String method(); org.spongepowered.asm.mixin.injection.At at(); }")
            put("com/llamalad7/mixinextras/sugar/Local.java", "package com.llamalad7.mixinextras.sugar; public @interface Local { int ordinal(); }")
            put("org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }")
            put("org/spongepowered/asm/mixin/Final.java", "package org.spongepowered.asm.mixin; public @interface Final {}")
            put("org/spongepowered/asm/mixin/Shadow.java", "package org.spongepowered.asm.mixin; public @interface Shadow {}")
            put("org/spongepowered/asm/mixin/injection/At.java", "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }")
            put("org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String method(); At at(); }")
            put("org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java", "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}")
        }
        val bridge = if (target) """
            static void invoke(Object receiver,String method,Class<?>[] types,Object... args) {
                try { var m=receiver.getClass().getSuperclass().getDeclaredMethod(method,types);m.setAccessible(true);m.invoke(receiver,args); }
                catch(ReflectiveOperationException failure) { throw new RuntimeException(failure); }
            }
            public static void main(Inventory inventory,ItemStack stack,Level level,Entity owner,EquipmentSlot slot,int index) {
                com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original=args->{ ((ItemStack)args[0]).inventoryTick((Level)args[1],(Entity)args[2],(EquipmentSlot)args[3]);return null; };
                invoke(inventory,"modporter\u0024main",new Class<?>[]{ItemStack.class,Level.class,Entity.class,EquipmentSlot.class,com.llamalad7.mixinextras.injector.wrapoperation.Operation.class,int.class},stack,level,owner,slot,original,index);
            }
            public static void tail(Inventory inventory) {
                invoke(inventory,"modporter\u0024equipment",new Class<?>[]{org.spongepowered.asm.mixin.injection.callback.CallbackInfo.class},new org.spongepowered.asm.mixin.injection.callback.CallbackInfo());
            }
            static final class Equipment extends com.modporter.generated.example.v2612.mixin.LegacyEquipmentTickMixin {}
            static void equipment(ItemStack stack,Level level,Entity owner,EquipmentSlot slot) {
                com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original=args->{ ((ItemStack)args[0]).inventoryTick((Level)args[1],(Entity)args[2],(EquipmentSlot)args[3]);return null; };
                invoke(new Equipment(),"modporter\u0024legacyEquipment",new Class<?>[]{ItemStack.class,Level.class,Entity.class,EquipmentSlot.class,com.llamalad7.mixinextras.injector.wrapoperation.Operation.class},stack,level,owner,slot,original);
            }
        """ else "static void equipment(ItemStack stack,Level level,Entity owner,EquipmentSlot slot) {}"
        put("probe/Driver.java", """
            package probe;
            import net.minecraft.world.item.*; import net.minecraft.world.level.Level; import net.minecraft.world.entity.*; import net.minecraft.world.entity.player.*;
            public class Driver {
                $bridge
                public static String run() {
                    StringBuilder result=new StringBuilder();
                    for(boolean client:new boolean[]{true,false}) {
                        Level level=client?new Level():new net.minecraft.server.level.ServerLevel();Player player=new Player(level);Inventory inventory=player.inventory;
                        for(int i=0;i<43;i++) inventory.slots[i]=new ItemStack(i==0||i==2||i==35?new ControlItem():new example.SourceItem(),i,i%6);
                        inventory.slots[5]=new ItemStack(null,5,5); Trace.events.clear(); inventory.tick();
                        for(int i=36;i<43;i++) equipment(inventory.slots[i],level,player,EquipmentSlot.OFFHAND);
                        result.append(Trace.events).append(':');for(var stack:inventory.slots)result.append(stack.getPopTime()).append(',');result.append(';');
                    }
                    Trace.events.clear();var level=new net.minecraft.server.level.ServerLevel();var npc=new Entity(level);var stack=new ItemStack(new example.SourceItem(),99,5);
                    equipment(stack,level,npc,EquipmentSlot.HEAD);result.append("NPC:").append(Trace.events).append(':').append(stack.getPopTime());return result.toString();
                }
            }
        """)
    }
}

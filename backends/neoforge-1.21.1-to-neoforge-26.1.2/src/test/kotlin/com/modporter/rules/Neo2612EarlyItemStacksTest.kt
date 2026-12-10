package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** ItemStacks a class constructs while it initializes, before 26.1.2 binds item components (Neo2612EarlyItemStacks). */
class Neo2612EarlyItemStacksTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun run(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun api(name: String): Path {
        val api = temp.resolve(name)
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike { net.minecraft.world.item.Item asItem(); }")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.minecraft.world.level.ItemLike {
                public Item asItem() { return this; }
                public ItemStack getDefaultInstance() { return new ItemStack(this); }
            }
        """)
        put(api, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item BONE = new Item(); }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public final class ItemStack { public ItemStack(net.minecraft.world.level.ItemLike item) {} }")
        put(api, "net/minecraft/core/particles/ParticleTypes.java", "package net.minecraft.core.particles; public class ParticleTypes { public static final Object ITEM = new Object(); }")
        put(api, "net/minecraft/core/particles/ItemParticleOption.java", """
            package net.minecraft.core.particles;
            public class ItemParticleOption { public ItemParticleOption(Object type, net.minecraft.world.item.ItemStack stack) {} }
        """)
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public abstract class Level {}")
        put(api, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public abstract class Entity { public void tick() {} public net.minecraft.world.level.Level level() { return null; } }
        """)
        put(api, "net/neoforged/bus/api/SubscribeEvent.java", "package net.neoforged.bus.api; public @interface SubscribeEvent {}")
        put(api, "net/neoforged/bus/api/Event.java", "package net.neoforged.bus.api; public abstract class Event {}")
        put(api, "net/neoforged/fml/event/IModBusEvent.java", "package net.neoforged.fml.event; public interface IModBusEvent {}")
        put(api, "net/neoforged/neoforge/event/entity/EntityAttributeCreationEvent.java", """
            package net.neoforged.neoforge.event.entity;
            public class EntityAttributeCreationEvent extends net.neoforged.bus.api.Event implements net.neoforged.fml.event.IModBusEvent {}
        """)
        return api
    }

    private val setup = """
        package example;
        class Setup {
            static net.minecraft.resources.ResourceLocation id;
            @net.neoforged.bus.api.SubscribeEvent
            static void attributes(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent event) { Boss.attributes(); }
        }
    """

    private val boss = """
        package example;
        public class Boss extends net.minecraft.world.entity.Entity {
            private static final net.minecraft.core.particles.ItemParticleOption BONE = new net.minecraft.core.particles.ItemParticleOption(
                net.minecraft.core.particles.ParticleTypes.ITEM, net.minecraft.world.item.Items.BONE.getDefaultInstance());
            public static int attributes() { return 1; }
            @Override public void tick() { emit(BONE); Drops.drop(this.level()); }
            private void emit(Object particle) {}
            %s
        }
    """

    private val drops = """
        package example;
        class Drops {
            static final net.minecraft.world.item.ItemStack STACK = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE);
            static Object drop(net.minecraft.world.level.Level level) { return STACK; }
        }
    """

    @Test fun `fields built before binding become memoized suppliers when every read runs after binding`() {
        val source = temp.resolve("lazy").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("lazy-api")
        put(source, "src/main/java/example/Setup.java", setup)
        val bossFile = put(source, "src/main/java/example/Boss.java", boss.format(""))
        val dropsFile = put(source, "src/main/java/example/Drops.java", drops)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = bossFile.readText()
        // Lich-like: initialized by a mod-bus attribute event, read only by the entity's own callback.
        assertTrue(text.contains("private static final java.util.function.Supplier<net.minecraft.core.particles.ItemParticleOption> BONE = " +
            "com.google.common.base.Suppliers.memoize(() -> new net.minecraft.core.particles.ItemParticleOption("), text)
        assertTrue(text.contains("emit(BONE.get());"), text)
        // Initialized only by an entity callback: after binding, no transport.
        assertEquals(drops.trimIndent(), dropsFile.readText())
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { "Boss.BONE" in it && "memoized supplier" in it && "mod-bus event EntityAttributeCreationEvent" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Drops ") && "needs no transport" in it }, notes.joinToString("\n"))
    }

    @Test fun `a read before binding fails closed with the path that reaches it`() {
        val source = temp.resolve("early").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("early-api")
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Boss.leak();"))
        val bossFile = put(source, "src/main/java/example/Boss.java", boss.format("static Object leak() { return BONE; }"))
        put(source, "src/main/java/example/Drops.java", drops)
        val before = bossFile.readText()
        val result = run(source, api)
        assertTrue(result.errors.any { "Cannot prove ItemStack construction after item component binding" in it && "Boss" in it &&
            "BONE is read before binding may have happened" in it && "mod-bus event EntityAttributeCreationEvent" in it }, result.errors.joinToString("\n"))
        assertEquals(before, bossFile.readText())
    }

    /** Platform and library types the in-world roots and the fresh-container rule name. */
    private fun worldApi(name: String): Path {
        val api = api(name)
        put(api, "net/minecraft/world/level/block/entity/BlockEntity.java", """
            package net.minecraft.world.level.block.entity;
            public abstract class BlockEntity { protected void loadAdditional(Object tag, Object registries) {} }
        """)
        put(api, "net/neoforged/neoforge/common/util/INBTSerializable.java", """
            package net.neoforged.neoforge.common.util;
            public interface INBTSerializable<T> { T serializeNBT(Object provider); void deserializeNBT(Object provider, T nbt); }
        """)
        put(api, "net/neoforged/neoforge/attachment/AttachmentType.java", """
            package net.neoforged.neoforge.attachment;
            public final class AttachmentType<T> {
                public static <S, T extends net.neoforged.neoforge.common.util.INBTSerializable<S>> AttachmentType<T> serializable(java.util.function.Supplier<T> factory) { return null; }
            }
        """)
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag {}")
        put(api, "dan200/computercraft/api/lua/LuaFunction.java", "package dan200.computercraft.api.lua; public @interface LuaFunction { boolean mainThread() default false; }")
        put(api, "net/minecraft/Util.java", """
            package net.minecraft;
            public class Util { public static <T> T make(T object, java.util.function.Consumer<? super T> consumer) { consumer.accept(object); return object; } }
        """)
        put(api, "com/google/common/collect/Maps.java", """
            package com.google.common.collect;
            public final class Maps { public static <K, V> java.util.HashMap<K, V> newHashMap() { return new java.util.HashMap<>(); } }
        """)
        return api
    }

    @Test fun `in-world callbacks prove class initializations and field reads after binding`() {
        val source = temp.resolve("world").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = worldApi("world-api")
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Display.touch(); Trades.touch();"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        // CC:Tweaked Lua functions run only on a running server's computers.
        val display = put(source, "src/main/java/example/Display.java", """
            package example;
            public class Display {
                protected static final net.minecraft.world.item.ItemStack STACK = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE);
                static void touch() {}
                Object line() { return STACK; }
            }
        """)
        put(source, "src/main/java/example/Peripheral.java", """
            package example;
            import dan200.computercraft.api.lua.LuaFunction;
            public class Peripheral {
                private final Display display = null;
                @LuaFunction(mainThread = true) public final Object size() { return display.line() == null ? later().get() : null; }
                // A returned lambda runs no earlier than the call that creates it.
                private java.util.function.Supplier<Object> later() { return () -> Totem.touch(); }
            }
        """)
        put(source, "src/main/java/example/Totem.java", """
            package example;
            class Totem {
                static final net.minecraft.world.item.ItemStack TOTEM = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE);
                static Object touch() { return null; }
            }
        """)
        // A block entity loads saved data only for a level.
        val ritual = put(source, "src/main/java/example/Ritual.java", """
            package example;
            class Ritual {
                static final net.minecraft.world.item.ItemStack STAFF = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE);
                static Ritual named(String name) { return null; }
            }
        """)
        put(source, "src/main/java/example/Altar.java", """
            package example;
            class Altar extends net.minecraft.world.level.block.entity.BlockEntity {
                @Override protected void loadAdditional(Object tag, Object registries) { Ritual.named("x"); }
            }
        """)
        // Attachment values are deserialized only for holders in a level.
        put(source, "src/main/java/example/Memory.java", """
            package example;
            enum Memory {
                SEA(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE));
                Memory(net.minecraft.world.item.ItemStack icon) {}
                static Memory parse(String name) { return SEA; }
            }
        """)
        put(source, "src/main/java/example/Data.java", """
            package example;
            import net.neoforged.neoforge.attachment.AttachmentType;
            import net.neoforged.neoforge.common.util.INBTSerializable;
            import net.minecraft.nbt.CompoundTag;
            public class Data implements INBTSerializable<CompoundTag> {
                public static final java.util.function.Supplier<AttachmentType<Data>> TYPE = () -> AttachmentType.<CompoundTag, Data>serializable(Data::new);
                @Override public CompoundTag serializeNBT(Object provider) { return null; }
                @Override public void deserializeNBT(Object provider, CompoundTag nbt) { Memory.parse(null); }
            }
        """)
        // A fresh map filled with new value objects is the same value whenever it is built.
        val trades = put(source, "src/main/java/example/Trades.java", """
            package example;
            public class Trades extends net.minecraft.world.entity.Entity {
                private static final java.util.Map<String, Listing[]> TRADES = net.minecraft.Util.make(com.google.common.collect.Maps.newHashMap(), (map) -> {
                    map.put("clerk", new Listing[] { new Listing(net.minecraft.world.item.Items.BONE, 2) });
                });
                static void touch() {}
                @Override public void tick() { Object offers = TRADES.get("clerk"); }
                static class Listing {
                    private final net.minecraft.world.item.ItemStack stack;
                    private final int cost;
                    Listing(net.minecraft.world.item.Item item, int cost) { this(new net.minecraft.world.item.ItemStack(item), cost); }
                    Listing(net.minecraft.world.item.ItemStack stack, int cost) { this.stack = stack; this.cost = cost; }
                }
            }
        """)
        // An enum nothing names cannot be initialized by the project.
        val unused = put(source, "src/main/java/example/Unused.java", """
            package example;
            public enum Unused {
                SLUGS(java.util.List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE)));
                Unused(java.util.List<net.minecraft.world.item.ItemStack> stacks) {}
            }
        """)
        val untouched = listOf(ritual, unused).associateWith { it.readText() }
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(display.readText().contains("protected static final java.util.function.Supplier<net.minecraft.world.item.ItemStack> STACK"), display.readText())
        assertTrue(display.readText().contains("return STACK.get();"), display.readText())
        assertTrue(notes.any { it.startsWith("Display.STACK") && "only third-party addons" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Ritual ") && "needs no transport" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Totem ") && "needs no transport" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Memory ") && "needs no transport" in it }, notes.joinToString("\n"))
        assertTrue(trades.readText().contains("private static final java.util.function.Supplier<java.util.Map<String, Listing[]>> TRADES"), trades.readText())
        assertTrue(trades.readText().contains("TRADES.get().get(\"clerk\")"), trades.readText())
        assertTrue(notes.any { it.startsWith("Unused ") && "nothing in the project initializes it" in it }, notes.joinToString("\n"))
        untouched.forEach { (file, text) -> assertEquals(text, file.readText()) }
    }

    @Test fun `in-world roots stay narrow`() {
        val source = temp.resolve("narrow").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = worldApi("narrow-api")
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Trades.touch(); new Data().deserializeNBT(null, null);"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Memory.java", """
            package example;
            enum Memory {
                SEA(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE));
                Memory(net.minecraft.world.item.ItemStack icon) {}
                static Memory parse(String name) { return SEA; }
            }
        """)
        // Constructed outside the attachment factory: deserializeNBT is no attachment read.
        put(source, "src/main/java/example/Data.java", """
            package example;
            import net.neoforged.neoforge.attachment.AttachmentType;
            import net.neoforged.neoforge.common.util.INBTSerializable;
            import net.minecraft.nbt.CompoundTag;
            public class Data implements INBTSerializable<CompoundTag> {
                public static final java.util.function.Supplier<AttachmentType<Data>> TYPE = () -> AttachmentType.<CompoundTag, Data>serializable(Data::new);
                @Override public CompoundTag serializeNBT(Object provider) { return null; }
                @Override public void deserializeNBT(Object provider, CompoundTag nbt) { Memory.parse(null); }
            }
        """)
        // A value class whose constructor does more than assign its fields is no value construction.
        put(source, "src/main/java/example/Trades.java", """
            package example;
            public class Trades extends net.minecraft.world.entity.Entity {
                static int built;
                private static final java.util.Map<String, Listing> TRADES = net.minecraft.Util.make(com.google.common.collect.Maps.newHashMap(), (map) -> {
                    map.put("clerk", new Listing(net.minecraft.world.item.Items.BONE));
                });
                static void touch() {}
                @Override public void tick() { Object offers = TRADES.get("clerk"); }
                static class Listing {
                    private final net.minecraft.world.item.ItemStack stack;
                    Listing(net.minecraft.world.item.Item item) { this.stack = new net.minecraft.world.item.ItemStack(item); built++; }
                }
            }
        """)
        // A class literal may initialize the enum reflectively.
        put(source, "src/main/java/example/Unused.java", """
            package example;
            public enum Unused {
                SLUGS(java.util.List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE)));
                Unused(java.util.List<net.minecraft.world.item.ItemStack> stacks) {}
            }
        """)
        put(source, "src/main/java/example/Codec.java", "package example; class Codec { static final Object TYPE = Unused.class; }")
        val result = run(source, api)
        assertTrue(result.errors.any { "Memory" in it && "Setup.java" in it }, result.errors.joinToString("\n"))
        assertTrue(result.errors.any { "Trades" in it && "not timing-pure" in it && "Listing" in it }, result.errors.joinToString("\n"))
        assertTrue(result.errors.any { "Unused" in it && "nothing in the project initializes Unused" in it }, result.errors.joinToString("\n"))
    }

    /** [api] plus Item#appendHoverText and the NeoForge ItemStackHandler, whose platform callers find their stack non-empty. */
    private fun stackCallbackApi(name: String): Path {
        val api = api(name)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.minecraft.world.level.ItemLike {
                public Item asItem() { return this; }
                public ItemStack getDefaultInstance() { return new ItemStack(this); }
                public void appendHoverText(ItemStack stack, Object context, java.util.List<Object> lines, Object flag) {}
                public void inventoryTick(ItemStack stack, Object level, Object entity, int slot, boolean selected) {}
            }
        """)
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", """
            package net.neoforged.neoforge.items;
            public class ItemStackHandler {
                public net.minecraft.world.item.ItemStack insertItem(int slot, net.minecraft.world.item.ItemStack stack, boolean simulate) { return stack; }
                protected int getStackLimit(int slot, net.minecraft.world.item.ItemStack stack) { return 64; }
            }
        """)
        return api
    }

    private val lore = """
        package example;
        enum Lore {
            SEA(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE));
            Lore(net.minecraft.world.item.ItemStack icon) {}
            static Lore parse(String name) { return SEA; }
        }
    """

    @Test fun `callbacks their platform runs only for a non-empty stack prove binding`() {
        val source = temp.resolve("stacks").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = stackCallbackApi("stacks-api")
        // Both items are created while mods load; their callbacks run only for a stack the platform found non-empty.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); new Phial(); new Vial();"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        val loreFile = put(source, "src/main/java/example/Lore.java", lore)
        put(source, "src/main/java/example/Phial.java", """
            package example;
            class Phial extends net.minecraft.world.item.Item {
                @Override public void appendHoverText(net.minecraft.world.item.ItemStack stack, Object context, java.util.List<Object> lines, Object flag) {
                    lines.add(Lore.parse("sea"));
                    lines.add(Chapter.values().length);
                }
            }
        """)
        // An enum initialized only through its implicit values().
        put(source, "src/main/java/example/Chapter.java", """
            package example;
            enum Chapter {
                ONE(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE));
                Chapter(net.minecraft.world.item.ItemStack icon) {}
            }
        """)
        // A subclass override reaching the class through super runs for the same stack.
        put(source, "src/main/java/example/Vial.java", """
            package example;
            class Vial extends Phial {
                @Override public void appendHoverText(net.minecraft.world.item.ItemStack stack, Object context, java.util.List<Object> lines, Object flag) {
                    super.appendHoverText(stack, context, lines, flag);
                }
            }
        """)
        val untouched = listOf(loreFile).associateWith { it.readText() }
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { it.startsWith("Lore ") && "needs no transport" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Chapter ") && "needs no transport" in it }, notes.joinToString("\n"))
        untouched.forEach { (file, text) -> assertEquals(text, file.readText()) }

        // The implicit values() call is a trigger of its own: called while mods load, it fails closed.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); new Phial(); new Vial(); Chapter.values();"))
        val early = run(source, api)
        assertTrue(early.errors.any { "Chapter" in it && "implicit values call" in it && "mod-bus event" in it }, early.errors.joinToString("\n"))
    }

    @Test fun `an item handler's stack limit runs only for a stack its insertion found non-empty`() {
        val source = temp.resolve("handler").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = stackCallbackApi("handler-api")
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); new Basin(); Totem.touch();"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Rituals.java", """
            package example;
            class Rituals {
                static final java.util.Set<Object> MULTIPLE = java.util.Set.of(net.minecraft.world.item.Items.BONE);
                static { Object staff = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE); }
            }
        """)
        put(source, "src/main/java/example/Basin.java", """
            package example;
            class Basin {
                private final net.neoforged.neoforge.items.ItemStackHandler handler = new net.neoforged.neoforge.items.ItemStackHandler() {
                    @Override protected int getStackLimit(int slot, net.minecraft.world.item.ItemStack stack) {
                        return Rituals.MULTIPLE.contains(stack) ? super.getStackLimit(slot, stack) : 1;
                    }
                };
            }
        """)
        // A control the same run must report: initialized while mods load.
        put(source, "src/main/java/example/Totem.java", """
            package example;
            class Totem {
                static { Object totem = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE); }
                static Object touch() { return null; }
            }
        """)
        val result = run(source, api)
        // The item storage family accepts the stateless stack limit override (Neo2612ItemStorageContracts#stackLimit); the class
        // it initializes is proven after binding.
        assertTrue(result.errors.none { "Item storage" in it }, result.errors.joinToString("\n"))
        assertTrue(result.errors.any { "Totem" in it && "mod-bus event" in it }, result.errors.joinToString("\n"))
        assertTrue(result.errors.none { "Rituals" in it && "ItemStack construction" in it }, result.errors.joinToString("\n"))
    }

    /** [stackCallbackApi] plus the 1.21.1 item colour interface and its NeoForge registration event. */
    private fun colorApi(name: String): Path {
        val api = stackCallbackApi(name)
        put(api, "net/minecraft/client/color/item/ItemColor.java", "package net.minecraft.client.color.item; public interface ItemColor { int getColor(net.minecraft.world.item.ItemStack stack, int layer); }")
        put(api, "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RegisterColorHandlersEvent extends net.neoforged.bus.api.Event {
                public static class Item extends RegisterColorHandlersEvent implements net.neoforged.fml.event.IModBusEvent {
                    public void register(net.minecraft.client.color.item.ItemColor color, net.minecraft.world.level.ItemLike... items) {}
                }
            }
        """)
        return api
    }

    @Test fun `item colours run only from the generated tables for non-empty stacks`() {
        val source = temp.resolve("colours").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = colorApi("colours-api")
        put(source, "src/main/java/example/Setup.java", setup)
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Lore.java", lore)
        put(source, "src/main/java/example/Chapter.java", """
            package example;
            enum Chapter {
                ONE(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE));
                Chapter(net.minecraft.world.item.ItemStack icon) {}
                static int tint() { return 1; }
            }
        """)
        // A colour class (BTV MemoryPhialColor) and a colour lambda, both registered while mods load.
        put(source, "src/main/java/example/Colors.java", """
            package example;
            class Colors {
                static final net.minecraft.world.item.Item PHIAL = new net.minecraft.world.item.Item();
                static class PhialColor implements net.minecraft.client.color.item.ItemColor {
                    @Override public int getColor(net.minecraft.world.item.ItemStack stack, int layer) { return Lore.parse("sea").hashCode(); }
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void colors(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item event) {
                    event.register(new PhialColor(), PHIAL);
                    event.register((stack, layer) -> Chapter.tint(), PHIAL);
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { it.startsWith("Lore ") && "needs no transport" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Chapter ") && "needs no transport" in it }, notes.joinToString("\n"))

        // A project call of the colour with a stack nothing proves non-empty stays its own unproven predecessor.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); new Colors.PhialColor().getColor(null, 0);"))
        val direct = run(source, api)
        assertTrue(direct.errors.any { "Lore" in it && "Setup.java" in it && "mod-bus event" in it }, direct.errors.joinToString("\n"))
    }

    @Test fun `a public static method nothing in the mod can call is a third-party entry accepted as platform-wide`() {
        val source = temp.resolve("entry").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("entry-api")
        put(source, "src/main/java/example/Setup.java", setup)
        val entry = "public static Object learn() { return BONE; }"
        val bossFile = put(source, "src/main/java/example/Boss.java", boss.format(entry))
        put(source, "src/main/java/example/Drops.java", drops)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(bossFile.readText().contains("return BONE.get();"), bossFile.readText())
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { it.startsWith("Platform-wide 26.1.2 difference accepted: Boss#learn") && "third-party caller" in it && "Boss (" in it },
            notes.joinToString("\n"))
        // Anything in the project that could run it keeps the path unproven: a method reference, a reflection string, a
        // non-public method, an annotation a loader dispatches by.
        val variants = mapOf(
            "reference" to (entry to "static Object ref() { java.util.function.Supplier<Object> s = Boss::learn; return s; }"),
            "reflection" to (entry to "static String name() { return \"learn\"; }"),
            "package-private" to ("static Object learn() { return BONE; }" to ""),
            "annotated" to ("@net.neoforged.bus.api.SubscribeEvent public static Object learn() { return BONE; }" to ""))
        for ((name, shape) in variants) {
            val (method, extra) = shape
            put(source, "src/main/java/example/Boss.java", boss.format("$method $extra"))
            val refused = run(source, api)
            assertTrue(refused.errors.any { "Boss" in it && "BONE is read before binding may have happened" in it }, "$name: " + refused.errors.joinToString("\n"))
        }
    }

    @Test fun `a public instance method nothing can reach through a supertype is a third-party entry accepted as platform-wide`() {
        val source = temp.resolve("instance-entry").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("instance-entry-api")
        put(api, "net/minecraft/world/Learner.java", "package net.minecraft.world; public interface Learner { Object learn(); }")
        put(source, "src/main/java/example/Setup.java", setup)
        val entry = "public Object learn() { return BONE; }"
        val bossFile = put(source, "src/main/java/example/Boss.java", boss.format(entry))
        put(source, "src/main/java/example/Drops.java", drops)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(bossFile.readText().contains("return BONE.get();"), bossFile.readText())
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { it.startsWith("Platform-wide 26.1.2 difference accepted: Boss#learn") && "public instance method that overrides or implements nothing" in it &&
            "no project class extends" in it && "third-party caller" in it }, notes.joinToString("\n"))
        // A supertype that declares it (a library interface the class or a project subclass implements, or java.lang.Object), or a
        // project call, keeps the path unproven.
        val variants = mapOf(
            "implements" to (boss.format(entry).replace("extends net.minecraft.world.entity.Entity", "extends net.minecraft.world.entity.Entity implements net.minecraft.world.Learner") to ""),
            "subclass" to (boss.format(entry) to "package example; public class Elite extends Boss implements net.minecraft.world.Learner {}"),
            "object" to (boss.format("public String toString() { return String.valueOf(BONE); }") to ""),
            "called" to (boss.format("$entry static Object call(Boss boss) { return boss.learn(); }") to ""))
        for ((name, shape) in variants) {
            val (bossText, elite) = shape
            put(source, "src/main/java/example/Boss.java", bossText)
            val eliteFile = source.resolve("src/main/java/example/Elite.java")
            if (elite.isEmpty()) eliteFile.deleteIfExists() else put(source, "src/main/java/example/Elite.java", elite)
            val refused = run(source, api)
            assertTrue(refused.errors.any { "Boss" in it && "BONE is read before binding may have happened" in it }, "$name: " + refused.errors.joinToString("\n"))
        }
    }

    /** [api] plus a static-initializer stack in Totem and the 1.21.1 menu provider types. */
    private fun menuApi(name: String): Path {
        val api = api(name)
        put(api, "net/minecraft/world/inventory/MenuConstructor.java",
            "package net.minecraft.world.inventory; public interface MenuConstructor { Object createMenu(int id, Object inventory, Object player); }")
        put(api, "net/minecraft/world/MenuProvider.java", "package net.minecraft.world; public interface MenuProvider extends net.minecraft.world.inventory.MenuConstructor {}")
        put(api, "net/minecraft/world/SimpleMenuProvider.java", """
            package net.minecraft.world;
            public final class SimpleMenuProvider implements MenuProvider {
                public SimpleMenuProvider(net.minecraft.world.inventory.MenuConstructor constructor, Object title) {}
                public Object createMenu(int id, Object inventory, Object player) { return null; }
            }
        """)
        return api
    }

    private val totem = """
        package example;
        class Totem {
            static { Object totem = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE); }
            static Object touch() { return null; }
        }
    """

    @Test fun `a function Objects requireNonNull returns to a dropped result runs nothing there`() {
        val source = temp.resolve("require").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("require-api")
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Keep.keep(() -> Totem.touch());"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Totem.java", totem)
        val keep = "package example; class Keep { static void keep(Runnable r) { %s } }"
        put(source, "src/main/java/example/Keep.java", keep.format("java.util.Objects.requireNonNull(r);"))
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        // The identity keeps a run through its result visible.
        put(source, "src/main/java/example/Keep.java", keep.format("java.util.Objects.requireNonNull(r, \"r\").run();"))
        val run = run(source, api)
        assertTrue(run.errors.any { "Totem" in it && "mod-bus event" in it }, run.errors.joinToString("\n"))
    }

    @Test fun `an enum instance field built from a stack becomes a memoized supplier per constant when every read runs after binding`() {
        val source = temp.resolve("enum").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("enum-api")
        // The mod-bus listener initializes the enum (BTV Memory: a data-run loot table names a constant); only the entity reads the stack.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Mem.A.name();"))
        put(source, "src/main/java/example/Boss.java", boss.format(
            "@Override public net.minecraft.world.level.Level level() { Mem.A.getItem(); Mem.A.getItemCopy(); return null; }"))
        put(source, "src/main/java/example/Drops.java", drops)
        val mem = """
            package example;
            public enum Mem {
                A(net.minecraft.world.item.Items.BONE);
                private final net.minecraft.world.item.ItemStack item;
                Mem(net.minecraft.world.item.Item item) { this.item = new net.minecraft.world.item.ItemStack(item); }
                public net.minecraft.world.item.ItemStack getItem() { return item; }
                public Object getItemCopy() { return this.item; }
            }
        """
        val file = put(source, "src/main/java/example/Mem.java", mem)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = file.readText()
        assertTrue("private final java.util.function.Supplier<net.minecraft.world.item.ItemStack> item;" in text, text)
        assertTrue("this.item = com.google.common.base.Suppliers.memoize(() -> new net.minecraft.world.item.ItemStack(item));" in text, text)
        assertTrue("return item.get();" in text && "return this.item.get();" in text, text)
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { "Mem.item" in it && "memoized supplier per enum constant" in it }, notes.joinToString("\n"))
        // A read before binding keeps failing closed.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Mem.A.getItem();"))
        put(source, "src/main/java/example/Mem.java", mem)
        val early = run(source, api)
        assertTrue(early.errors.any { "Mem" in it && "item is read before binding may have happened" in it }, early.errors.joinToString("\n"))
        // So does a field that is not private final.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Mem.A.name();"))
        put(source, "src/main/java/example/Mem.java", mem.replace("private final net.minecraft.world.item.ItemStack item;", "net.minecraft.world.item.ItemStack item;"))
        val open = run(source, api)
        assertTrue(open.errors.any { "Mem" in it && "private final instance field" in it }, open.errors.joinToString("\n"))
    }

    @Test fun `a function a method runs directly runs during the call that passed it`() {
        val source = temp.resolve("during").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("during-api")
        // Each runs its parameter in its own body; only the entity's own call passes the stack-building function.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); Each.each(() -> {});"))
        put(source, "src/main/java/example/Boss.java", boss.format(
            "@Override public net.minecraft.world.level.Level level() { Each.each(Boss::touchTotem); return null; } static void touchTotem() { Totem.touch(); }"))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Totem.java", totem)
        val each = "package example; class Each { static void each(Runnable r) { %s } }"
        put(source, "src/main/java/example/Each.java", each.format("r.run();"))
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        // Run later from a lambda of the method, it may run whenever that lambda does: every caller stays a predecessor.
        put(source, "src/main/java/example/Each.java", each.format("Later.LATER.add(() -> r.run());"))
        put(source, "src/main/java/example/Later.java", "package example; class Later { static final java.util.List<Runnable> LATER = new java.util.ArrayList<>(); }")
        val deferred = run(source, api)
        assertTrue(deferred.errors.any { "Totem" in it }, deferred.errors.joinToString("\n"))
    }

    @Test fun `a menu constructor given to SimpleMenuProvider runs only for a player of a level`() {
        val source = temp.resolve("menu").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = menuApi("menu-api")
        val opened = "Boss.attributes(); Object provider = new net.minecraft.world.SimpleMenuProvider(Menu::new, null);"
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", opened))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Totem.java", totem)
        put(source, "src/main/java/example/Menu.java", "package example; class Menu { Menu(int id, Object inventory, Object player) { Totem.touch(); } }")
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { it.startsWith("Totem ") && "needs no transport" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("A menu constructor given to SimpleMenuProvider") && "ServerPlayer.java:1426" in it }, notes.joinToString("\n"))
        // A project call that may dispatch to the provider's createMenu while mods load keeps the path unproven.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();",
            "Boss.attributes(); net.minecraft.world.MenuProvider provider = new net.minecraft.world.SimpleMenuProvider(Menu::new, null); provider.createMenu(0, null, null);"))
        val direct = run(source, api)
        assertTrue(direct.errors.any { "Totem" in it && "project call of createMenu" in it && "mod-bus event" in it }, direct.errors.joinToString("\n"))
        // So does a method reference to a library provider's createMenu that the project runs while mods load.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();",
            "Boss.attributes(); net.minecraft.world.MenuProvider provider = new net.minecraft.world.SimpleMenuProvider(Menu::new, null); " +
                "java.util.Objects.requireNonNullElse((net.minecraft.world.inventory.MenuConstructor) provider::createMenu, null);"))
        val referenced = run(source, api)
        assertTrue(referenced.errors.any { "Totem" in it && "project method reference" in it && "mod-bus event" in it }, referenced.errors.joinToString("\n"))
    }

    @Test fun `a path that may pass an empty stack keeps failing closed`() {
        val source = temp.resolve("empty").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = stackCallbackApi("empty-api")
        // The project calls the tooltip itself while mods load, with a stack nothing proves non-empty.
        put(source, "src/main/java/example/Setup.java", setup.replace("Boss.attributes();", "Boss.attributes(); new Phial().appendHoverText(null, null, null, null); new Charm();"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Lore.java", lore)
        put(source, "src/main/java/example/Phial.java", """
            package example;
            class Phial extends net.minecraft.world.item.Item {
                @Override public void appendHoverText(net.minecraft.world.item.ItemStack stack, Object context, java.util.List<Object> lines, Object flag) {
                    lines.add(Lore.parse("sea"));
                }
            }
        """)
        // An unclassified stack callback is no proof either.
        put(source, "src/main/java/example/Charm.java", """
            package example;
            class Charm extends net.minecraft.world.item.Item {
                @Override public void inventoryTick(net.minecraft.world.item.ItemStack stack, Object level, Object entity, int slot, boolean selected) { Totem.touch(); }
            }
        """)
        put(source, "src/main/java/example/Totem.java", """
            package example;
            class Totem {
                static { Object totem = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE); }
                static Object touch() { return null; }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.any { "Lore" in it && "Setup.java" in it && "mod-bus event" in it }, result.errors.joinToString("\n"))
        assertTrue(result.errors.any { "Totem" in it && "inventoryTick" in it }, result.errors.joinToString("\n"))
    }

    @Test fun `a library keeps its public fields and fails closed`() {
        val source = temp.resolve("library").createDirectories()
        put(source, "settings.gradle", "rootProject.name = 'shared'\n")
        val api = api("library-api")
        put(source, "src/main/java/example/Setup.java", setup)
        put(source, "src/main/java/example/Boss.java", boss.format("").replace("private static final net.minecraft.core.particles.ItemParticleOption BONE",
            "public static final net.minecraft.core.particles.ItemParticleOption BONE"))
        put(source, "src/main/java/example/Drops.java", drops)
        val result = run(source, api)
        assertTrue(result.errors.any { "Boss" in it && "BONE is a public field of a library type" in it }, result.errors.joinToString("\n"))
    }

    @Test fun `initializers whose value depends on when they run keep failing closed`() {
        val source = temp.resolve("impure").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("impure-api")
        put(source, "src/main/java/example/Setup.java", setup)
        put(source, "src/main/java/example/Boss.java", """
            package example;
            public class Boss extends net.minecraft.world.entity.Entity {
                static int count;
                private static final net.minecraft.world.item.ItemStack STACK = make(count);
                static net.minecraft.world.item.ItemStack make(int n) { return new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE); }
                public static int attributes() { count++; return 1; }
                @Override public void tick() { Object read = STACK; }
            }
        """)
        put(source, "src/main/java/example/Drops.java", drops)
        val result = run(source, api)
        assertTrue(result.errors.any { "Boss" in it && "is not timing-pure" in it }, result.errors.joinToString("\n"))
    }
}

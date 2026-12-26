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
        fun setupColours(dirName: String, setupText: String): Pair<Path, Path> {
            val source = temp.resolve(dirName).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            val api = colorApi("$dirName-api")
            put(source, "src/main/java/example/Setup.java", setupText)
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
            return source to api
        }
        val (source, api) = setupColours("colours", setup)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val notes = result.notes.filter { it.section == "ItemStacks before component binding" }.map { it.text }
        assertTrue(notes.any { it.startsWith("Lore ") && "needs no transport" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Chapter ") && "needs no transport" in it }, notes.joinToString("\n"))

        // A project call of the colour with a stack nothing proves non-empty stays its own unproven predecessor.
        val (directSource, directApi) = setupColours("colours-direct",
            setup.replace("Boss.attributes();", "Boss.attributes(); new Colors.PhialColor().getColor(null, 0);"))
        val direct = run(directSource, directApi)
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

    @Test fun `non-static mixin hooks on in-world instance types prove post-binding while static, clinit, and Block mixins fail closed`() {
        fun setupMixinCase(name: String, mixinCode: String): PassResult {
            val source = temp.resolve(name).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            val api = api("$name-api")
            put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }")
            put(api, "org/spongepowered/asm/mixin/injection/At.java", "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }")
            put(api, "org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); }")
            put(api, "com/llamalad7/mixinextras/injector/ModifyReturnValue.java", "package com.llamalad7.mixinextras.injector; public @interface ModifyReturnValue { String[] method(); org.spongepowered.asm.mixin.injection.At[] at(); }")
            put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
            put(source, "src/main/java/example/ToolModule.java", """
                package example;
                public class ToolModule {
                    public static net.minecraft.world.item.ItemStack prototype = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE);
                    public static boolean check(boolean prev, net.minecraft.world.entity.Entity e) { return prev || prototype != null; }
                }
            """)
            put(source, "src/main/java/example/TestMixin.java", mixinCode)
            return run(source, api)
        }

        val ok = setupMixinCase("mixin-entity-ok", """
            package example;
            import com.llamalad7.mixinextras.injector.ModifyReturnValue;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            @Mixin(Entity.class)
            public class TestMixin {
                @ModifyReturnValue(method = "fireImmune", at = @At("RETURN"))
                private boolean isFireImmune(boolean prev) {
                    return ToolModule.check(prev, (Entity)(Object)this);
                }
            }
        """)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString("\n"))

        val staticHook = setupMixinCase("mixin-static-fail", """
            package example;
            import com.llamalad7.mixinextras.injector.ModifyReturnValue;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            @Mixin(Entity.class)
            public class TestMixin {
                @ModifyReturnValue(method = "fireImmune", at = @At("RETURN"))
                private static boolean isFireImmune(boolean prev) {
                    return ToolModule.check(prev, null);
                }
            }
        """)
        assertTrue(staticHook.errors.isNotEmpty(), "Expected static mixin hook to fail closed")

        val blockMixin = setupMixinCase("mixin-block-fail", """
            package example;
            import com.llamalad7.mixinextras.injector.ModifyReturnValue;
            import net.minecraft.world.level.block.Block;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            @Mixin(Block.class)
            public class TestMixin {
                @ModifyReturnValue(method = "getSpeedFactor", at = @At("RETURN"))
                private boolean onBlock(boolean prev) {
                    return ToolModule.check(prev, null);
                }
            }
        """)
        assertTrue(blockMixin.errors.isNotEmpty(), "Expected Block mixin hook to fail closed")

        val clinitMixin = setupMixinCase("mixin-clinit-fail", """
            package example;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(Entity.class)
            public class TestMixin {
                @Inject(method = "<clinit>", at = @At("RETURN"))
                private void onClinit() {
                    ToolModule.check(false, null);
                }
            }
        """)
        assertTrue(clinitMixin.errors.isNotEmpty(), "Expected <clinit> mixin hook to fail closed")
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

    private fun rendererApi(name: String): Path {
        val api = api(name)
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack {}")
        put(api, "net/minecraft/client/renderer/MultiBufferSource.java", "package net.minecraft.client.renderer; public interface MultiBufferSource {}")
        put(api, "net/minecraft/world/level/block/entity/BlockEntity.java", "package net.minecraft.world.level.block.entity; public abstract class BlockEntity {}")
        put(api, "net/minecraft/client/model/EntityModel.java", "package net.minecraft.client.model; public abstract class EntityModel<T extends net.minecraft.world.entity.Entity> {}")
        put(api, "net/minecraft/client/renderer/entity/EntityRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public abstract class EntityRenderer<T> { public void render(T entity, float yaw, float pt, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light) {} }
        """)
        put(api, "net/minecraft/client/renderer/entity/EntityRenderers.java", """
            package net.minecraft.client.renderer.entity;
            public final class EntityRenderers {
                public static <T> void register(Object type, java.util.function.Function<Object, EntityRenderer<T>> provider) {}
            }
        """)
        put(api, "net/minecraft/client/renderer/entity/layers/RenderLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public abstract class RenderLayer<T, M> {
                public abstract void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, T entity, float f1, float f2, float f3, float f4, float f5, float f6);
            }
        """)
        put(api, "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java", """
            package net.minecraft.client.renderer.blockentity;
            public interface BlockEntityRenderer<T extends net.minecraft.world.level.block.entity.BlockEntity> {
                void render(T blockEntity, float partialTick, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay);
            }
        """)
        put(api, "net/minecraft/client/renderer/blockentity/BlockEntityRenderers.java", """
            package net.minecraft.client.renderer.blockentity;
            public final class BlockEntityRenderers {
                public static <T extends net.minecraft.world.level.block.entity.BlockEntity> void register(Object type, java.util.function.Function<Object, BlockEntityRenderer<T>> provider) {}
            }
        """)
        put(api, "com/google/common/base/Suppliers.java", """
            package com.google.common.base;
            public final class Suppliers {
                public static <T> java.util.function.Supplier<T> memoize(java.util.function.Supplier<T> delegate) { return delegate; }
            }
        """)
        put(api, "net/minecraft/core/dispenser/BlockSource.java", """
            package net.minecraft.core.dispenser;
            public final class BlockSource {
                public net.minecraft.world.level.Level level() { return null; }
            }
        """)
        put(api, "net/minecraft/core/dispenser/DefaultDispenseItemBehavior.java", """
            package net.minecraft.core.dispenser;
            public class DefaultDispenseItemBehavior {
                protected net.minecraft.world.item.ItemStack execute(BlockSource source, net.minecraft.world.item.ItemStack stack) { return stack; }
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/RenderHandEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RenderHandEvent extends net.neoforged.bus.api.Event {}
        """)
        put(api, "net/neoforged/neoforge/client/event/ScreenEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class ScreenEvent extends net.neoforged.bus.api.Event {}
        """)
        put(api, "net/minecraft/world/item/context/UseOnContext.java", """
            package net.minecraft.world.item.context;
            public class UseOnContext {
                public net.minecraft.world.level.Level getLevel() { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/context/BlockPlaceContext.java", """
            package net.minecraft.world.item.context;
            public class BlockPlaceContext extends UseOnContext {}
        """)
        put(api, "net/minecraft/world/level/block/Block.java", """
            package net.minecraft.world.level.block;
            public class Block implements net.minecraft.world.level.ItemLike {
                public net.minecraft.world.item.Item asItem() { return null; }
                public Object getStateForPlacement(net.minecraft.world.item.context.BlockPlaceContext context) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.minecraft.world.level.ItemLike {
                public Item asItem() { return this; }
                public ItemStack getDefaultInstance() { return new ItemStack(this); }
                public Object useOn(net.minecraft.world.item.context.UseOnContext context) { return null; }
            }
        """)
        return api
    }

    private fun analyzeEarlyStacks(source: Path, api: Path): com.modporter.rules.neoforge1211to2612.Neo2612EarlyItemStacks {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val parser = com.github.javaparser.JavaParser(config)
        val units = java.nio.file.Files.walk(source.resolve("src/main/java")).use { stream ->
            stream.filter { java.nio.file.Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                .map { parser.parse(it).result.orElseThrow() }
                .toList()
        }
        return com.modporter.rules.neoforge1211to2612.Neo2612EarlyItemStacks(units, solver).also { it.analyze() }
    }

    @Test fun `pre-binding RenderLayer constructor ItemStack field is memoized and idempotent`() {
        val source = temp.resolve("render-layer").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = rendererApi("render-layer-api")
        put(source, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); net.minecraft.client.renderer.entity.EntityRenderers.register(null, CustomRenderer::new);"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/CustomModel.java", """
            package example;
            public class CustomModel extends net.minecraft.client.model.EntityModel<Boss> {}
        """)
        put(source, "src/main/java/example/CustomRenderer.java", """
            package example;
            public class CustomRenderer extends net.minecraft.client.renderer.entity.EntityRenderer<Boss> {
                private final CustomLayer layer;
                public CustomRenderer(Object ctx) { this.layer = new CustomLayer(); }
            }
        """)
        val layerFile = put(source, "src/main/java/example/CustomLayer.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomLayer extends net.minecraft.client.renderer.entity.layers.RenderLayer<Boss, CustomModel> {
                private final ItemStack stack;
                public CustomLayer() {
                    stack = new ItemStack(Items.BONE);
                }
                @Override
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, Boss entity, float f1, float f2, float f3, float f4, float f5, float f6) {
                    use(stack);
                    use(this.stack);
                }
                private void use(ItemStack s) {}
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val transformed = layerFile.readText()
        assertTrue("java.util.function.Supplier<ItemStack> stack;" in transformed, transformed)
        assertTrue("Suppliers.memoize(() -> new ItemStack(Items.BONE))" in transformed, transformed)
        assertTrue("use(stack.get());" in transformed && "use(this.stack.get());" in transformed, transformed)
        assertTrue("Class.forName" !in transformed && "getDeclared" !in transformed && "setAccessible" !in transformed, transformed)
        val rerun = analyzeEarlyStacks(source, api)
        assertTrue(rerun.errors().isEmpty(), rerun.errors().joinToString("\n"))
        assertEquals(0, rerun.transports)
    }

    @Test fun `pre-binding BlockEntityRenderer inline ItemStack field is memoized and idempotent`() {
        val source = temp.resolve("ber-inline").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = rendererApi("ber-inline-api")
        put(source, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); net.minecraft.client.renderer.blockentity.BlockEntityRenderers.register(null, CustomBER::new);"))
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/CustomBE.java", """
            package example;
            public class CustomBE extends net.minecraft.world.level.block.entity.BlockEntity {}
        """)
        val berFile = put(source, "src/main/java/example/CustomBER.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomBER implements net.minecraft.client.renderer.blockentity.BlockEntityRenderer<CustomBE> {
                private final ItemStack icon = new ItemStack(Items.BONE);
                public CustomBER(Object ctx) {}
                @Override
                public void render(CustomBE be, float pt, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, int overlay) {
                    consume(icon);
                }
                private void consume(ItemStack s) {}
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val transformed = berFile.readText()
        assertTrue("java.util.function.Supplier<ItemStack> icon =" in transformed && "Suppliers.memoize(() -> new ItemStack(Items.BONE))" in transformed, transformed)
        assertTrue("consume(icon.get());" in transformed, transformed)
        val rerun = analyzeEarlyStacks(source, api)
        assertTrue(rerun.errors().isEmpty(), rerun.errors().joinToString("\n"))
        assertEquals(0, rerun.transports)
    }

    @Test fun `pre-binding instance ItemStack fields fail closed on early reads or non-private non-final modifiers`() {
        val api = rendererApi("instance-fail-api")
        fun case(name: String, layerSource: String): com.modporter.core.pipeline.PassResult {
            val source = temp.resolve(name).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            put(source, "src/main/java/example/Setup.java", setup.replace(
                "Boss.attributes();",
                "Boss.attributes(); net.minecraft.client.renderer.entity.EntityRenderers.register(null, CustomRenderer::new);"))
            put(source, "src/main/java/example/Boss.java", boss.format(""))
            put(source, "src/main/java/example/Drops.java", drops)
            put(source, "src/main/java/example/CustomModel.java", """
                package example;
                public class CustomModel extends net.minecraft.client.model.EntityModel<Boss> {}
            """)
            put(source, "src/main/java/example/CustomRenderer.java", """
                package example;
                public class CustomRenderer extends net.minecraft.client.renderer.entity.EntityRenderer<Boss> {
                    public CustomRenderer(Object ctx) { new CustomLayer(); }
                }
            """)
            put(source, "src/main/java/example/CustomLayer.java", layerSource)
            return run(source, api)
        }
        val earlyRead = case("instance-fail-early-read", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomLayer extends net.minecraft.client.renderer.entity.layers.RenderLayer<Boss, CustomModel> {
                private final ItemStack stack;
                public CustomLayer() {
                    stack = new ItemStack(Items.BONE);
                    System.out.println(stack);
                }
                @Override
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, Boss entity, float f1, float f2, float f3, float f4, float f5, float f6) {}
            }
        """)
        assertTrue(earlyRead.errors.any { "CustomLayer" in it && "read before binding may have happened" in it }, earlyRead.errors.joinToString("\n"))

        val nonPrivate = case("instance-fail-non-private", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomLayer extends net.minecraft.client.renderer.entity.layers.RenderLayer<Boss, CustomModel> {
                public final ItemStack stack = new ItemStack(Items.BONE);
                @Override
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, Boss entity, float f1, float f2, float f3, float f4, float f5, float f6) {
                    System.out.println(stack);
                }
            }
        """)
        assertTrue(nonPrivate.errors.any { "CustomLayer" in it && "not a private final instance field" in it }, nonPrivate.errors.joinToString("\n"))

        val nonFinal = case("instance-fail-non-final", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomLayer extends net.minecraft.client.renderer.entity.layers.RenderLayer<Boss, CustomModel> {
                private ItemStack stack = new ItemStack(Items.BONE);
                @Override
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, Boss entity, float f1, float f2, float f3, float f4, float f5, float f6) {
                    System.out.println(stack);
                }
            }
        """)
        assertTrue(nonFinal.errors.any { "CustomLayer" in it && "not a private final instance field" in it }, nonFinal.errors.joinToString("\n"))
    }

    @Test fun `post-binding Entity#tick instantiated class with instance ItemStack stays untouched`() {
        val source = temp.resolve("post-instance").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = rendererApi("post-instance-api")
        put(source, "src/main/java/example/Setup.java", setup)
        put(source, "src/main/java/example/Boss.java", """
            package example;
            public class Boss extends net.minecraft.world.entity.Entity {
                public static int attributes() { return 1; }
                @Override public void tick() { new PostHelper().use(); }
            }
        """)
        put(source, "src/main/java/example/Drops.java", drops)
        val helperSource = """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            class PostHelper {
                private final ItemStack stack = new ItemStack(Items.BONE);
                void use() { Object o = stack; }
            }
        """
        val helperFile = put(source, "src/main/java/example/PostHelper.java", helperSource)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(helperSource.trimIndent(), helperFile.readText().trimIndent())
        assertTrue(result.notes.any { "PostHelper" in it.text && "needs no transport" in it.text }, result.notes.joinToString("\n"))
    }

    @Test fun `BlockSource dispense callbacks and RenderHandEvent prove post-binding while ScreenEvent fails closed`() {
        val api = rendererApi("dispense-hand-api")
        val positive = temp.resolve("dispense-hand-positive").createDirectories()
        put(positive, "gradle.properties", "mod_id=example\n")
        put(positive, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); net.minecraft.client.renderer.entity.EntityRenderers.register(null, CustomRenderer::new); new CustomDispense(); new CustomUseItem(); new CustomBlock();"))
        put(positive, "src/main/java/example/Boss.java", boss.format(""))
        put(positive, "src/main/java/example/Drops.java", drops)
        put(positive, "src/main/java/example/CustomModel.java", """
            package example;
            public class CustomModel extends net.minecraft.client.model.EntityModel<Boss> {}
        """)
        put(positive, "src/main/java/example/CustomRenderer.java", """
            package example;
            public class CustomRenderer extends net.minecraft.client.renderer.entity.EntityRenderer<Boss> {
                private final CustomLayer layer;
                public CustomRenderer(Object ctx) { this.layer = new CustomLayer(); }
                @Override
                public void render(Boss entity, float yaw, float pt, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light) {
                    layer.render(pose, buf, light, entity, 0f, 0f, pt, 0f, 0f, 0f);
                }
            }
        """)
        val layerFile = put(positive, "src/main/java/example/CustomLayer.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomLayer extends net.minecraft.client.renderer.entity.layers.RenderLayer<Boss, CustomModel> {
                private final ItemStack stack;
                public CustomLayer() {
                    stack = new ItemStack(Items.BONE);
                }
                @Override
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, Boss entity, float f1, float f2, float f3, float f4, float f5, float f6) {
                    use(stack);
                }
                private void use(ItemStack s) {}
            }
        """)
        put(positive, "src/main/java/example/ClientHooks.java", """
            package example;
            import net.minecraft.client.renderer.entity.layers.RenderLayer;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RenderHandEvent;
            public class ClientHooks {
                @SubscribeEvent
                public void onRenderHand(RenderHandEvent event) {
                    drawLayer(null);
                }
                private void drawLayer(RenderLayer<Boss, CustomModel> layer) {
                    if (layer != null) layer.render(null, null, 0, null, 0f, 0f, 0f, 0f, 0f, 0f);
                }
            }
        """)
        val projectileSource = """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class ProjectileActor {
                private final ItemStack payload;
                public ProjectileActor() {
                    this.payload = new ItemStack(Items.BONE);
                }
                public Object use() { return payload; }
            }
        """
        val projectileFile = put(positive, "src/main/java/example/ProjectileActor.java", projectileSource)
        put(positive, "src/main/java/example/CustomDispense.java", """
            package example;
            import net.minecraft.core.dispenser.BlockSource;
            import net.minecraft.core.dispenser.DefaultDispenseItemBehavior;
            import net.minecraft.world.item.ItemStack;
            public class CustomDispense extends DefaultDispenseItemBehavior {
                @Override
                protected ItemStack execute(BlockSource source, ItemStack stack) {
                    new ProjectileActor().use();
                    return stack;
                }
            }
        """)
        put(positive, "src/main/java/example/CustomUseItem.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.context.UseOnContext;
            public class CustomUseItem extends Item {
                @Override
                public Object useOn(UseOnContext context) {
                    return new ProjectileActor().use();
                }
            }
        """)
        put(positive, "src/main/java/example/CustomBlock.java", """
            package example;
            import net.minecraft.world.item.context.BlockPlaceContext;
            import net.minecraft.world.level.block.Block;
            public class CustomBlock extends Block {
                @Override
                public Object getStateForPlacement(BlockPlaceContext context) {
                    return new ProjectileActor().use();
                }
            }
        """)
        val result = run(positive, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val transformed = layerFile.readText()
        assertTrue("java.util.function.Supplier<ItemStack> stack;" in transformed, transformed)
        assertTrue("Suppliers.memoize(() -> new ItemStack(Items.BONE))" in transformed, transformed)
        assertTrue("use(stack.get());" in transformed, transformed)
        assertEquals(projectileSource.trimIndent(), projectileFile.readText().trimIndent())
        val rerun = analyzeEarlyStacks(positive, api)
        assertTrue(rerun.errors().isEmpty(), rerun.errors().joinToString("\n"))
        assertEquals(0, rerun.transports)

        val uiNegative = temp.resolve("dispense-hand-negative-screen").createDirectories()
        put(uiNegative, "gradle.properties", "mod_id=example\n")
        put(uiNegative, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); net.minecraft.client.renderer.entity.EntityRenderers.register(null, CustomRenderer::new);"))
        put(uiNegative, "src/main/java/example/Boss.java", boss.format(""))
        put(uiNegative, "src/main/java/example/Drops.java", drops)
        put(uiNegative, "src/main/java/example/CustomModel.java", """
            package example;
            public class CustomModel extends net.minecraft.client.model.EntityModel<Boss> {}
        """)
        put(uiNegative, "src/main/java/example/CustomRenderer.java", """
            package example;
            public class CustomRenderer extends net.minecraft.client.renderer.entity.EntityRenderer<Boss> {
                private final CustomLayer layer;
                public CustomRenderer(Object ctx) { this.layer = new CustomLayer(); }
                @Override
                public void render(Boss entity, float yaw, float pt, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light) {
                    layer.render(pose, buf, light, entity, 0f, 0f, pt, 0f, 0f, 0f);
                }
            }
        """)
        put(uiNegative, "src/main/java/example/CustomLayer.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomLayer extends net.minecraft.client.renderer.entity.layers.RenderLayer<Boss, CustomModel> {
                private final ItemStack stack;
                public CustomLayer() {
                    stack = new ItemStack(Items.BONE);
                }
                @Override
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, Boss entity, float f1, float f2, float f3, float f4, float f5, float f6) {
                    use(stack);
                }
                private void use(ItemStack s) {}
            }
        """)
        put(uiNegative, "src/main/java/example/ClientHooks.java", """
            package example;
            import net.minecraft.client.renderer.entity.layers.RenderLayer;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.ScreenEvent;
            public class ClientHooks {
                @SubscribeEvent
                public void onScreen(ScreenEvent event) {
                    drawLayer(null);
                }
                private void drawLayer(RenderLayer<Boss, CustomModel> layer) {
                    if (layer != null) layer.render(null, null, 0, null, 0f, 0f, 0f, 0f, 0f, 0f);
                }
            }
        """)
        val uiResult = run(uiNegative, api)
        assertTrue(uiResult.errors.any { "CustomLayer" in it && "ScreenEvent" in it && "not a classified binding context" in it },
            uiResult.errors.joinToString("\n"))
    }

    @Test fun `read-only player and inventory stack getters do not count as stack constructions on pre-binding paths`() {
        val positive = temp.resolve("readonly-getter-ok").createDirectories()
        put(positive, "gradle.properties", "mod_id=example\n")
        val api = api("readonly-getter-api")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND, OFF_HAND }")
        put(api, "net/minecraft/world/entity/EquipmentSlot.java", "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND }")
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.item.ItemStack;
            public abstract class LivingEntity extends Entity {
                public ItemStack getItemInHand(InteractionHand hand) { return null; }
                public ItemStack getMainHandItem() { return null; }
                public ItemStack getItemBySlot(EquipmentSlot slot) { return null; }
            }
        """)
        put(api, "net/minecraft/world/entity/player/Inventory.java", """
            package net.minecraft.world.entity.player;
            import net.minecraft.world.item.ItemStack;
            public class Inventory {
                public ItemStack getSelectedItem() { return null; }
            }
        """)
        put(api, "net/minecraft/world/entity/player/Player.java", """
            package net.minecraft.world.entity.player;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public abstract class Player extends LivingEntity {
                @Override public ItemStack getItemBySlot(EquipmentSlot slot) { return null; }
            }
        """)
        put(api, "net/minecraft/client/gui/screens/Screen.java", """
            package net.minecraft.client.gui.screens;
            public class Screen {
                public Screen() {}
            }
        """)
        put(positive, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); openNow(null, null);"))
        put(positive, "src/main/java/example/Boss.java", boss.format(""))
        put(positive, "src/main/java/example/Drops.java", drops)
        put(positive, "src/main/java/example/KitScreen.java", """
            package example;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.player.Inventory;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            public class KitScreen extends Screen {
                private final ItemStack held;
                private final ItemStack selected;
                public KitScreen(Player player, Inventory inventory) {
                    this.held = player.getItemInHand(InteractionHand.MAIN_HAND);
                    ItemStack main = player.getMainHandItem();
                    this.selected = main != null ? inventory.getSelectedItem() : null;
                }
            }
        """)
        put(positive, "src/main/java/example/SetupHelper.java", """
            package example;
            class SetupHelper {}
        """)
        // Adjust Setup.java to invoke KitScreen constructor from the @SubscribeEvent pre-binding hook
        put(positive, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                static net.minecraft.resources.ResourceLocation id;
                @net.neoforged.bus.api.SubscribeEvent
                static void attributes(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent event) {
                    Boss.attributes();
                    new KitScreen(null, null);
                }
            }
        """)
        val posResult = run(positive, api)
        assertTrue(posResult.errors.isEmpty(), posResult.errors.joinToString("\n"))

        // Negative 1: project LivingEntity subclass overriding getItemBySlot makes LivingEntity#getItemInHand fail closed
        val overrideNeg = temp.resolve("readonly-getter-override-neg").createDirectories()
        put(overrideNeg, "gradle.properties", "mod_id=example\n")
        put(overrideNeg, "src/main/java/example/Boss.java", boss.format(""))
        put(overrideNeg, "src/main/java/example/Drops.java", drops)
        put(overrideNeg, "src/main/java/example/CustomMob.java", """
            package example;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CustomMob extends LivingEntity {
                @Override public ItemStack getItemBySlot(EquipmentSlot slot) { return new ItemStack(Items.BONE); }
            }
        """)
        put(overrideNeg, "src/main/java/example/MobScreen.java", """
            package example;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class MobScreen {
                private final ItemStack held;
                public MobScreen(LivingEntity entity) {
                    this.held = entity.getItemInHand(InteractionHand.MAIN_HAND);
                }
            }
        """)
        put(overrideNeg, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void attributes(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent event) {
                    Boss.attributes();
                    new MobScreen(null);
                }
            }
        """)
        val overrideResult = run(overrideNeg, api)
        assertTrue(overrideResult.errors.any { "MobScreen" in it }, overrideResult.errors.joinToString("\n"))

        // Negative 2: Items.BONE.getDefaultInstance() on the same pre-binding path is still rejected
        val defaultNeg = temp.resolve("readonly-getter-default-neg").createDirectories()
        put(defaultNeg, "gradle.properties", "mod_id=example\n")
        put(defaultNeg, "src/main/java/example/Boss.java", boss.format(""))
        put(defaultNeg, "src/main/java/example/Drops.java", drops)
        put(defaultNeg, "src/main/java/example/BadScreen.java", """
            package example;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class BadScreen {
                private final ItemStack stack;
                public BadScreen(Player player) {
                    ItemStack p = player.getItemInHand(InteractionHand.MAIN_HAND);
                    this.stack = p != null ? p : Items.BONE.getDefaultInstance();
                }
            }
        """)
        put(defaultNeg, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void attributes(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent event) {
                    Boss.attributes();
                    new BadScreen(null);
                }
            }
        """)
        val defaultResult = run(defaultNeg, api)
        assertTrue(defaultResult.errors.any { "BadScreen" in it }, defaultResult.errors.joinToString("\n"))
    }

    @Test fun `deferred local item stacks in pre-binding setup become memoized suppliers`() {
        val api = api("deferred-local-api")
        val source = temp.resolve("deferred-local").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/Registrar.java", """
            package example;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import java.util.function.Function;
            public interface Registrar {
                void register(String key, Function<String, Object> fn);
            }
            class RegistrarImpl implements Registrar {
                final Map<String, Function<String, Object>> map = new LinkedHashMap<>();
                @Override public void register(String key, Function<String, Object> fn) { map.put(key, fn); }
            }
        """)
        val pluginFile = put(source, "src/main/java/example/Setup.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void attributes(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent event) {
                    registerAll(new RegistrarImpl());
                }
                static void registerAll(Registrar handler) {
                    final ItemStack bone = new ItemStack(Items.BONE);
                    final ItemStack copied = Items.BONE.getDefaultInstance();
                    handler.register("a", s -> bone);
                    handler.register("b", boneArg -> boneArg + ":" + copied);
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = pluginFile.readText()
        assertTrue(text.contains("final java.util.function.Supplier<ItemStack> bone = com.google.common.base.Suppliers.memoize(() -> new ItemStack(Items.BONE));"), text)
        assertTrue(text.contains("final java.util.function.Supplier<ItemStack> copied = com.google.common.base.Suppliers.memoize(() -> Items.BONE.getDefaultInstance());"), text)
        assertTrue(text.contains("handler.register(\"a\", s -> bone.get());"), text)
        assertTrue(text.contains("handler.register(\"b\", boneArg -> boneArg + \":\" + copied.get());"), text)
        // Test 5 check: shadowed lambda param `bone` in an additional lambda stays untouched
        val shadowSource = temp.resolve("deferred-local-shadow").createDirectories()
        put(shadowSource, "gradle.properties", "mod_id=example\n")
        put(shadowSource, "src/main/java/example/Registrar.java", """
            package example;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import java.util.function.Function;
            public interface Registrar {
                void register(String key, Function<String, Object> fn);
            }
            class RegistrarImpl implements Registrar {
                final Map<String, Function<String, Object>> map = new LinkedHashMap<>();
                @Override public void register(String key, Function<String, Object> fn) { map.put(key, fn); }
            }
        """)
        val shadowFile = put(shadowSource, "src/main/java/example/Setup.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void attributes(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent event) {
                    registerAll(new RegistrarImpl());
                }
                static void registerAll(Registrar handler) {
                    final ItemStack bone = new ItemStack(Items.BONE);
                    handler.register("a", s -> bone);
                    handler.register("shadow", bone -> bone + "!");
                }
            }
        """)
        val shadowResult = run(shadowSource, api)
        assertTrue(shadowResult.errors.isEmpty(), shadowResult.errors.joinToString("\n"))
        val shadowText = shadowFile.readText()
        assertTrue(shadowText.contains("handler.register(\"a\", s -> bone.get());"), shadowText)
        assertTrue(shadowText.contains("handler.register(\"shadow\", bone -> bone + \"!\");"), shadowText)
    }

    @Test fun `multi-module common deferred local item stack triggered from loader @Mod becomes memoized supplier`() {
        val api = api("multimodule-local-api")
        put(api, "net/neoforged/fml/common/Mod.java", "package net.neoforged.fml.common; public @interface Mod { String value(); }")
        val root = temp.resolve("multimodule-local").createDirectories()
        val common = root.resolve("common")
        val neoforge = root.resolve("neoforge")
        put(root, "gradle.properties", "mod_id=example\n")
        put(neoforge, "gradle.properties", "mod_id=example\n")
        put(common, "src/main/java/example/Registrar.java", """
            package example;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import java.util.function.Function;
            public interface Registrar {
                void register(String key, Function<String, Object> fn);
            }
            class RegistrarImpl implements Registrar {
                final Map<String, Function<String, Object>> map = new LinkedHashMap<>();
                @Override public void register(String key, Function<String, Object> fn) { map.put(key, fn); }
            }
        """)
        val commonPlugin = put(common, "src/main/java/example/CommonPlugin.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class CommonPlugin {
                public static void registerAll() {
                    final Registrar handler = new RegistrarImpl();
                    final ItemStack emerald = new ItemStack(Items.BONE);
                    handler.register("a", s -> emerald);
                }
            }
        """)
        put(neoforge, "src/main/java/example/LoaderMod.java", """
            package example;
            @net.neoforged.fml.common.Mod("example")
            public class LoaderMod {
                public LoaderMod() {
                    CommonPlugin.registerAll();
                }
            }
        """)
        val rootsList = listOf(common.resolve("src/main/java"), neoforge.resolve("src/main/java"))
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        rootsList.forEach { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(
            context, { config }, { solver },
            javaRoots = { rootsList },
            mainJavaRoots = { rootsList.map { it.toAbsolutePath().normalize() }.toSet() }
        ).apply(neoforge)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val rewritten = commonPlugin.readText()
        assertTrue(rewritten.contains("final java.util.function.Supplier<ItemStack> emerald = com.google.common.base.Suppliers.memoize(() -> new ItemStack(Items.BONE));"), rewritten)
        assertTrue(rewritten.contains("handler.register(\"a\", s -> emerald.get());"), rewritten)
        assertTrue(result.notes.any { it.section == "ItemStacks before component binding" && "CommonPlugin.emerald" in it.text }, result.notes.joinToString("\n"))
    }

    @Test fun `local item stacks read immediately or outside closures or in post-binding methods are untouched`() {
        val api = api("deferred-local-neg-api")
        val source = temp.resolve("deferred-local-neg").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/Boss.java", boss.format(""))
        put(source, "src/main/java/example/Drops.java", drops)
        put(source, "src/main/java/example/Registrar.java", """
            package example;
            import java.util.function.Function;
            public interface Registrar {
                void register(String key, Function<String, Object> fn);
            }
        """)
        val immFile = put(source, "src/main/java/example/Setup.java", """
            package example;
            import java.util.List;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void attributes(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent event) {
                    Boss.attributes();
                    final ItemStack immediate = new ItemStack(Items.BONE);
                    List.of("a").forEach(k -> use(immediate));
                    final ItemStack syncRead = new ItemStack(Items.BONE);
                    use(syncRead);
                    registerLate(syncRead);
                }
                static void use(Object o) {}
                static void registerLate(ItemStack stack) {
                    Registrar r = (k, fn) -> {};
                    r.register("k", s -> stack);
                }
            }
        """)
        val tickFile = put(source, "src/main/java/example/TickEntity.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class TickEntity extends net.minecraft.world.entity.Entity {
                @Override public void tick() {
                    final ItemStack bone = new ItemStack(Items.BONE);
                    java.util.function.Supplier<ItemStack> s = () -> bone;
                    use(s);
                }
                private void use(Object o) {}
            }
        """)
        val immBefore = immFile.readText()
        val tickBefore = tickFile.readText()
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(immBefore, immFile.readText())
        assertEquals(tickBefore, tickFile.readText())
    }

    @Test fun `polymorphic interface method reference with delegating decorator still reaches pre-binding @Mod caller`() {
        val api = api("poly-method-ref-api")
        put(api, "net/neoforged/fml/common/Mod.java", "package net.neoforged.fml.common; public @interface Mod { String value(); }")
        val root = temp.resolve("poly-method-ref").createDirectories()
        val common = root.resolve("common")
        val neoforge = root.resolve("neoforge")
        put(root, "gradle.properties", "mod_id=example\n")
        put(neoforge, "gradle.properties", "mod_id=example\n")
        put(common, "src/main/java/example/Registrar.java", """
            package example;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import java.util.function.Function;
            public interface Registrar {
                void register(String key, Function<String, Object> fn);
            }
            class RegistrarImpl implements Registrar {
                final Map<String, Function<String, Object>> map = new LinkedHashMap<>();
                @Override public void register(String key, Function<String, Object> fn) { map.put(key, fn); }
            }
        """)
        put(common, "src/main/java/example/Plugin.java", """
            package example;
            public interface Plugin {
                void register(Registrar h);
            }
        """)
        put(common, "src/main/java/example/DecoratedPlugin.java", """
            package example;
            public final class DecoratedPlugin implements Plugin {
                private final Plugin inner;
                public DecoratedPlugin(Plugin inner) { this.inner = inner; }
                @Override public void register(Registrar h) { inner.register(h); }
            }
        """)
        val commonPlugin = put(common, "src/main/java/example/CommonPlugin.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public final class CommonPlugin implements Plugin {
                @Override public void register(Registrar h) {
                    final ItemStack bone = new ItemStack(Items.BONE);
                    h.register("a", s -> bone);
                }
            }
        """)
        put(common, "src/main/java/example/PluginManager.java", """
            package example;
            import java.util.List;
            import java.util.function.BiConsumer;
            public class PluginManager {
                public void load(List<Plugin> plugins) { runAll(plugins, Plugin::register); }
                void runAll(List<Plugin> plugins, BiConsumer<Plugin, Registrar> fn) {
                    Registrar r = new RegistrarImpl();
                    plugins.forEach(p -> fn.accept(p, r));
                }
            }
        """)
        put(neoforge, "src/main/java/example/LoaderMod.java", """
            package example;
            @net.neoforged.fml.common.Mod("example")
            public class LoaderMod {
                public LoaderMod() {
                    new PluginManager().load(java.util.List.of());
                }
            }
        """)
        val rootsList = listOf(common.resolve("src/main/java"), neoforge.resolve("src/main/java"))
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        rootsList.forEach { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(
            context, { config }, { solver },
            javaRoots = { rootsList },
            mainJavaRoots = { rootsList.map { it.toAbsolutePath().normalize() }.toSet() }
        ).apply(neoforge)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val rewritten = commonPlugin.readText()
        assertTrue(rewritten.contains("final java.util.function.Supplier<ItemStack> bone = com.google.common.base.Suppliers.memoize(() -> new ItemStack(Items.BONE));"), rewritten)
        assertTrue(rewritten.contains("h.register(\"a\", s -> bone.get());"), rewritten)
    }

    @Test fun `StuckInBodyLayer renderStuckItem proves post-binding and instance analysis isolates constructors`() {
        val api = rendererApi("stuck-layer-api")
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public abstract class LivingEntity extends Entity {}
        """)
        put(api, "net/minecraft/client/renderer/entity/layers/StuckInBodyLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public abstract class StuckInBodyLayer<T extends net.minecraft.world.entity.LivingEntity, M> extends RenderLayer<T, M> {
                @Override
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, T entity, float f1, float f2, float f3, float f4, float f5, float f6) {}
                protected abstract void renderStuckItem(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, net.minecraft.world.entity.Entity entity, float x, float y, float z, float pt);
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/EntityRenderersEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class EntityRenderersEvent {
                public static class AddLayers extends net.neoforged.bus.api.Event implements net.neoforged.fml.event.IModBusEvent {}
            }
        """)

        val positive = temp.resolve("stuck-layer-positive").createDirectories()
        put(positive, "gradle.properties", "mod_id=example\n")
        put(positive, "src/main/java/example/Setup.java", setup)
        put(positive, "src/main/java/example/Boss.java", """
            package example;
            public class Boss extends net.minecraft.world.entity.LivingEntity {
                public static int attributes() { return 1; }
                @Override public void tick() { new AbstractDart(this.level(), this); }
            }
        """)
        put(positive, "src/main/java/example/AbstractDart.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.Level;
            public abstract class AbstractDart extends Entity {
                protected AbstractDart(Level level) {}
                public AbstractDart(Level level, LivingEntity shooter) {
                    use(new ItemStack(Items.BONE));
                }
                private void use(ItemStack s) {}
            }
        """)
        put(positive, "src/main/java/example/GoldenDart.java", """
            package example;
            import net.minecraft.world.level.Level;
            public class GoldenDart extends AbstractDart {
                public GoldenDart(Level level) { super(level); }
            }
        """)
        put(positive, "src/main/java/example/StuckDart.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.Level;
            public class StuckDart extends Entity {
                public StuckDart(Level level) {
                    use(new ItemStack(Items.BONE));
                }
                private void use(ItemStack s) {}
            }
        """)
        put(positive, "src/main/java/example/CustomStuckLayer.java", """
            package example;
            import java.util.function.Function;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            public class CustomStuckLayer extends net.minecraft.client.renderer.entity.layers.StuckInBodyLayer<LivingEntity, Object> {
                private final Function<Entity, GoldenDart> golden;
                private final Function<Entity, StuckDart> stuck;
                public CustomStuckLayer(Function<Entity, GoldenDart> golden, Function<Entity, StuckDart> stuck) {
                    this.golden = golden;
                    this.stuck = stuck;
                }
                @Override
                protected void renderStuckItem(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, Entity entity, float x, float y, float z, float pt) {
                    golden.apply(entity);
                    stuck.apply(entity);
                }
            }
        """)
        put(positive, "src/main/java/example/ClientEvents.java", """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public class ClientEvents {
                @SubscribeEvent
                public static void onAddLayers(EntityRenderersEvent.AddLayers event) {
                    new CustomStuckLayer(e -> new GoldenDart(e.level()), e -> new StuckDart(e.level()));
                }
            }
        """)
        val posResult = run(positive, api)
        assertTrue(posResult.errors.isEmpty(), posResult.errors.joinToString("\n"))

        val negative = temp.resolve("stuck-layer-negative").createDirectories()
        put(negative, "gradle.properties", "mod_id=example\n")
        put(negative, "src/main/java/example/Setup.java", setup)
        put(negative, "src/main/java/example/Boss.java", boss.format(""))
        put(negative, "src/main/java/example/Drops.java", drops)
        put(negative, "src/main/java/example/EarlyDart.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.Level;
            public class EarlyDart extends Entity {
                public EarlyDart(Level level) {
                    use(new ItemStack(Items.BONE));
                }
                public EarlyDart(Level level, LivingEntity unused) {}
                private void use(ItemStack s) {}
            }
        """)
        put(negative, "src/main/java/example/ClientEvents.java", """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public class ClientEvents {
                @SubscribeEvent
                public static void onAddLayers(EntityRenderersEvent.AddLayers event) {
                    new EarlyDart(null);
                }
            }
        """)
        val negResult = run(negative, api)
        assertTrue(negResult.errors.any { "EarlyDart" in it && "AddLayers" in it }, negResult.errors.joinToString("\n"))
    }

    @Test fun `AbstractCookingRecipe deferred repair stack call is exempt from early ItemStack failure while ordinary getItems fails closed`() {
        val api = api("cooking-repair-api")
        put(api, "net/minecraft/world/item/ItemStackTemplate.java", """
            package net.minecraft.world.item;
            public final class ItemStackTemplate {
                public ItemStackTemplate(Object holder) {}
            }
        """)
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public class Ingredient {
                public ItemStack[] getItems() { return new ItemStack[0]; }
                public java.util.stream.Stream<Object> items() { return java.util.stream.Stream.empty(); }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public abstract class AbstractCookingRecipe {
                public AbstractCookingRecipe(Object type, String group, Object category, Ingredient ingredient, ItemStack result, float exp, int time) {}
            }
        """)
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public <I extends T> I register(String name, java.util.function.Supplier<I> factory) {
                    return factory.get();
                }
            }
        """)

        val positive = temp.resolve("cooking-repair-positive").createDirectories()
        put(positive, "gradle.properties", "mod_id=example\n")
        val repairFile = put(positive, "src/main/java/example/RepairRecipe.java", """
            package example;
            import net.minecraft.world.item.crafting.AbstractCookingRecipe;
            import net.minecraft.world.item.crafting.Ingredient;
            public class RepairRecipe extends AbstractCookingRecipe {
                public RepairRecipe(String group, Object category, Ingredient ingredient, int time) {
                    super(null, group, category, ingredient, ingredient.getItems()[0], 0.0F, time);
                }
            }
        """)
        put(positive, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Recipes {
                static final DeferredRegister<Object> SERIALIZERS = new DeferredRegister<>();
                static final Object REPAIR = SERIALIZERS.register("repair", () -> new RepairRecipe("g", null, new Ingredient(), 100));
            }
        """)
        val posResult = run(positive, api)
        assertTrue(posResult.errors.isEmpty(), posResult.errors.joinToString("\n"))
        val repairText = repairFile.readText()
        assertTrue("ItemStackTemplate" in repairText && "items().findFirst().orElseThrow()" in repairText, repairText)

        val negative = temp.resolve("cooking-repair-negative").createDirectories()
        put(negative, "gradle.properties", "mod_id=example\n")
        put(negative, "src/main/java/example/PlainConsumer.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            public class PlainConsumer {
                public PlainConsumer(Ingredient ingredient) {
                    ItemStack stack = ingredient.getItems()[0];
                }
            }
        """)
        put(negative, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Recipes {
                static final DeferredRegister<Object> SERIALIZERS = new DeferredRegister<>();
                static final Object PLAIN = SERIALIZERS.register("plain", () -> new PlainConsumer(new Ingredient()));
            }
        """)
        val negResult = run(negative, api)
        assertTrue(negResult.errors.any { "PlainConsumer" in it }, negResult.errors.joinToString("\n"))
    }

    @Test fun `BlockEntityType Builder of is post-binding when create runs only in EntityBlock newBlockEntity`() {
        fun beApi(name: String): Path {
            val api = rendererApi(name)
            put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
            put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
            put(api, "net/minecraft/world/level/block/EntityBlock.java", """
                package net.minecraft.world.level.block;
                public interface EntityBlock {
                    net.minecraft.world.level.block.entity.BlockEntity newBlockEntity(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state);
                }
            """)
            put(api, "net/minecraft/world/level/block/entity/BlockEntityType.java", """
                package net.minecraft.world.level.block.entity;
                public class BlockEntityType<T extends BlockEntity> {
                    @FunctionalInterface public interface BlockEntitySupplier<T extends BlockEntity> {
                        T create(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state);
                    }
                    public T create(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) { return null; }
                    public static final class Builder<T extends BlockEntity> {
                        public static <T extends BlockEntity> Builder<T> of(BlockEntitySupplier<? extends T> factory, net.minecraft.world.level.block.Block... blocks) { return null; }
                        public BlockEntityType<T> build(Object type) { return null; }
                    }
                }
            """)
            put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
                package net.neoforged.neoforge.registries;
                public class DeferredRegister<T> {
                    public <I extends T> java.util.function.Supplier<I> register(String name, java.util.function.Supplier<I> sup) { return sup; }
                }
            """)
            return api
        }

        val positive = temp.resolve("be-factory-pos").createDirectories()
        put(positive, "gradle.properties", "mod_id=example\n")
        val api = beApi("be-factory-api")
        put(positive, "src/main/java/example/MyBe.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class MyBe extends BlockEntity {
                private ItemStack tool;
                public MyBe(BlockPos pos, BlockState state) {
                    this.tool = new ItemStack(Items.BONE);
                }
            }
        """)
        put(positive, "src/main/java/example/OtherBe.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class OtherBe extends BlockEntity {
                public OtherBe(BlockPos pos, BlockState state) {}
            }
        """)
        put(positive, "src/main/java/example/MyBlock.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.EntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class MyBlock extends Block implements EntityBlock {
                @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    return ModBes.MY_BE.get().create(pos, state);
                }
            }
        """)
        put(positive, "src/main/java/example/ModBes.java", """
            package example;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import java.util.function.Supplier;
            public class ModBes {
                public static final DeferredRegister<BlockEntityType<?>> BES = new DeferredRegister<>();
                public static final Supplier<BlockEntityType<MyBe>> MY_BE = BES.register("my", () -> BlockEntityType.Builder.of(MyBe::new).build(null));
                public static final Supplier<BlockEntityType<OtherBe>> OTHER_BE = BES.register("other", () -> BlockEntityType.Builder.of(OtherBe::new).build(null));
                @SubscribeEvent
                static void onAttr(EntityAttributeCreationEvent event) {
                    // Calling OtherBe create pre-binding must not taint disjoint BlockEntityType<MyBe>
                    OTHER_BE.get().create(null, null);
                }
            }
        """)
        val posResult = run(positive, api)
        assertTrue(posResult.errors.isEmpty(), posResult.errors.joinToString("\n"))

        val negative = temp.resolve("be-factory-neg").createDirectories()
        put(negative, "gradle.properties", "mod_id=example\n")
        put(negative, "src/main/java/example/MyBe.java", positive.resolve("src/main/java/example/MyBe.java").readText())
        put(negative, "src/main/java/example/ModBes.java", """
            package example;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import java.util.function.Supplier;
            public class ModBes {
                public static final DeferredRegister<BlockEntityType<?>> BES = new DeferredRegister<>();
                public static final Supplier<BlockEntityType<MyBe>> MY_BE = BES.register("my", () -> BlockEntityType.Builder.of(MyBe::new).build(null));
                @SubscribeEvent
                static void onAttr(EntityAttributeCreationEvent event) {
                    MY_BE.get().create(null, null);
                }
            }
        """)
        val negResult = run(negative, api)
        assertTrue(negResult.errors.any { "MyBe" in it && "BlockEntityType#create" in it }, negResult.errors.joinToString("\n"))
    }

    @Test fun `deferred recipe builder lambda in invokes does not pull transform into pre-binding path`() {
        val api = api("b2-invokes-api")
        put(api, "java/util/function/UnaryOperator.java", "package java.util.function; public interface UnaryOperator<T> { T apply(T t); }")
        put(api, "java/util/function/Consumer.java", "package java.util.function; public interface Consumer<T> { void accept(T t); }")
        val pos = temp.resolve("b2-invokes-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/Gen.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.function.Consumer;
            import java.util.function.UnaryOperator;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class Gen {
                interface Recipe { void build(Consumer<Object> c); }
                final List<Recipe> all = new ArrayList<>();
                Recipe make(UnaryOperator<ItemStack> transform) {
                    Recipe r = c -> transform.apply(new ItemStack(Items.BONE));
                    all.add(r);
                    return r;
                }
                final Recipe R = make(s -> {
                    new ItemStack(Items.BONE);
                    return s;
                });
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Gen();
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))
    }

    @Test fun `ItemStack copy and IItemHandler getStackInSlot scan project implementors strictly`() {
        val api = api("b3-handler-api")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack {
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack copy() { return this; }
                public ItemStack copyWithCount(int count) { return this; }
            }
        """)
        put(api, "net/neoforged/neoforge/items/IItemHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.item.ItemStack;
            public interface IItemHandler {
                int getSlots();
                ItemStack getStackInSlot(int slot);
            }
        """)
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.item.ItemStack;
            public class ItemStackHandler implements IItemHandler {
                @Override public int getSlots() { return 1; }
                @Override public ItemStack getStackInSlot(int slot) { return null; }
            }
        """)
        val pos = temp.resolve("b3-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/Storage.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.items.IItemHandler;
            import net.neoforged.neoforge.items.ItemStackHandler;
            public class Storage {
                public Storage(IItemHandler h, ItemStackHandler sh) {
                    ItemStack a = h.getStackInSlot(0).copy();
                    ItemStack b = sh.getStackInSlot(0).copyWithCount(1);
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Storage(null, null);
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))

        // Negative: project IItemHandler implementor building a fresh ItemStack MUST fail closed.
        val neg = temp.resolve("b3-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/Storage.java", pos.resolve("src/main/java/example/Storage.java").readText())
        put(neg, "src/main/java/example/BadHandler.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.neoforged.neoforge.items.IItemHandler;
            public class BadHandler implements IItemHandler {
                @Override public int getSlots() { return 1; }
                @Override public ItemStack getStackInSlot(int slot) { return new ItemStack(Items.BONE); }
            }
        """)
        val negRes = run(neg, api)
        assertTrue(negRes.errors.any { "Storage" in it && "BadHandler" in it }, negRes.errors.joinToString("\n"))
    }

    @Test fun `registrate menu and ponder sinks classify post-binding callbacks while outer supplier stays pre-binding`() {
        val api = api("b4-sinks-api")
        put(api, "com/tterrag/registrate/util/nullness/NonNullSupplier.java", """
            package com.tterrag.registrate.util.nullness;
            public interface NonNullSupplier<T> { T get(); }
        """)
        put(api, "com/tterrag/registrate/builders/MenuBuilder.java", """
            package com.tterrag.registrate.builders;
            public class MenuBuilder<T, S, P> {
                public interface MenuFactory<T> { T create(Object type, int id, Object inv); }
                public interface ForgeMenuFactory<T> { T create(Object type, int id, Object inv, Object buf); }
                public interface ScreenFactory<T, S> { S create(T menu, Object inv, Object title); }
            }
        """)
        put(api, "com/tterrag/registrate/AbstractRegistrate.java", """
            package com.tterrag.registrate;
            import com.tterrag.registrate.builders.MenuBuilder;
            import com.tterrag.registrate.util.nullness.NonNullSupplier;
            public class AbstractRegistrate<S extends AbstractRegistrate<S>> {
                public <T, SC> MenuBuilder<T, SC, S> menu(String name, MenuBuilder.ForgeMenuFactory<T> factory, NonNullSupplier<MenuBuilder.ScreenFactory<T, SC>> screenFactory) { return null; }
            }
        """)
        put(api, "net/createmod/ponder/api/scene/PonderStoryBoard.java", """
            package net.createmod.ponder.api.scene;
            public interface PonderStoryBoard { void program(Object scene, Object util); }
        """)
        put(api, "net/createmod/ponder/api/registration/MultiSceneBuilder.java", """
            package net.createmod.ponder.api.registration;
            import net.createmod.ponder.api.scene.PonderStoryBoard;
            public interface MultiSceneBuilder {
                MultiSceneBuilder addStoryBoard(String schematic, PonderStoryBoard board);
            }
        """)
        put(api, "net/createmod/ponder/foundation/PonderSceneBuilder.java", """
            package net.createmod.ponder.foundation;
            import java.util.function.Consumer;
            public class PonderSceneBuilder {
                public void addInstruction(Consumer<Object> instruction) {}
            }
        """)
        val pos = temp.resolve("b4-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/MyMenu.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class MyMenu {
                public MyMenu(Object type, int id, Object inv, Object buf) { new ItemStack(Items.BONE); }
            }
        """)
        put(pos, "src/main/java/example/MyScreen.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class MyScreen {
                public MyScreen(MyMenu menu, Object inv, Object title) { new ItemStack(Items.BONE); }
            }
        """)
        put(pos, "src/main/java/example/Regs.java", """
            package example;
            import com.tterrag.registrate.AbstractRegistrate;
            import net.createmod.ponder.api.registration.MultiSceneBuilder;
            import net.createmod.ponder.foundation.PonderSceneBuilder;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class Regs {
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    AbstractRegistrate<?> reg = null;
                    reg.menu("m", MyMenu::new, () -> MyScreen::new);
                    MultiSceneBuilder mb = null;
                    mb.addStoryBoard("s", (sc, u) -> new ItemStack(Items.BONE));
                    PonderSceneBuilder pb = null;
                    pb.addInstruction(sc -> new ItemStack(Items.BONE));
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))

        // Negative: instantiating a class with a constructor ItemStack directly inside the outer NonNullSupplier<ScreenFactory> MUST fail closed.
        val neg = temp.resolve("b4-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/MyMenu.java", pos.resolve("src/main/java/example/MyMenu.java").readText())
        put(neg, "src/main/java/example/MyScreen.java", pos.resolve("src/main/java/example/MyScreen.java").readText())
        put(neg, "src/main/java/example/BadSupplierHelper.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class BadSupplierHelper {
                public BadSupplierHelper() { new ItemStack(Items.BONE); }
            }
        """)
        put(neg, "src/main/java/example/Regs.java", """
            package example;
            import com.tterrag.registrate.AbstractRegistrate;
            public class Regs {
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    AbstractRegistrate<?> reg = null;
                    reg.menu("m", MyMenu::new, () -> { new BadSupplierHelper(); return MyScreen::new; });
                }
            }
        """)
        val negRes = run(neg, api)
        assertTrue(negRes.errors.any { "BadSupplierHelper" in it }, "Outer NonNullSupplier construction must fail closed: ${negRes.errors}")
    }

    @Test fun `constructor slice lazy transport wraps pure array field slice and rejects mutated inputs or escaping locals`() {
        val api = api("b5-slice-api")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack {
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
                public void setDamageValue(int dmg) {}
            }
        """)
        put(api, "net/minecraft/core/Holder.java", """
            package net.minecraft.core;
            public interface Holder<T> {
                T value();
                interface Reference<T> extends Holder<T> {}
            }
        """)
        put(api, "net/minecraft/core/Registry.java", """
            package net.minecraft.core;
            import java.util.Optional;
            public interface Registry<T> {
                Optional<Holder.Reference<T>> getHolder(net.minecraft.resources.ResourceLocation id);
            }
        """)
        put(api, "net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            import net.minecraft.core.Registry;
            import net.minecraft.world.item.Item;
            public class BuiltInRegistries {
                public static final Registry<Item> ITEM = null;
            }
        """)
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation {
                public static ResourceLocation parse(String s) { return new ResourceLocation(); }
            }
        """)
        put(api, "net/minecraft/Util.java", """
            package net.minecraft;
            import java.util.function.Consumer;
            public class Util {
                public static <T> T make(T object, Consumer<? super T> consumer) { consumer.accept(object); return object; }
            }
        """)
        put(api, "net/minecraft/client/gui/screens/Screen.java", "package net.minecraft.client.gui.screens; public class Screen {}")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public abstract class Entity { public void tick() {} public net.minecraft.world.level.Level level() { return null; } }")

        val pos = temp.resolve("b5-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        val entryFile = put(pos, "src/main/java/example/Entry.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.Util;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ItemStack;
            public class Entry {
                private final String[] icons;
                private final ItemStack[] iconsTex;
                public Entry(String[] input) {
                    this.icons = input;
                    List<ItemStack> stacks = new ArrayList<>();
                    for (String icon : icons) {
                        String[] split = icon.split(";");
                        int amount = split.length > 1 ? Integer.parseInt(split[1]) : 1;
                        int meta = split.length > 2 ? Integer.parseInt(split[2]) : 0;
                        BuiltInRegistries.ITEM.getHolder(ResourceLocation.parse(split[0])).ifPresent(h -> {
                            stacks.add(Util.make(new ItemStack(h.value(), amount), s -> s.setDamageValue(meta)));
                        });
                    }
                    iconsTex = new ItemStack[stacks.size()];
                    for (int i = 0; i < stacks.size(); i++) {
                        iconsTex[i] = stacks.get(i);
                    }
                }
                public ItemStack[] getIcons() {
                    return this.iconsTex;
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Entry(new String[]{"minecraft:bone;1;0"});
                }
            }
        """)
        put(pos, "src/main/java/example/Viewer.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            public class Viewer extends Entity {
                @Override public void tick() {
                    new Entry(new String[]{"minecraft:bone;1;0"}).getIcons();
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))
        val out = entryFile.readText()
        assertContains(out, "Supplier<ItemStack[]> iconsTex")
        assertContains(out, "Suppliers.memoize")
        assertContains(out, "modporterLazyResult = new ItemStack[stacks.size()]")
        assertContains(out, "modporterLazyResult[i] = stacks.get(i)")
        assertContains(out, "return this.iconsTex.get();")

        // Negative 1: local declared inside the slice escaping past `hi` MUST refuse transport and fail closed.
        val neg = temp.resolve("b5-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/Entry.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class Entry {
                private final ItemStack[] iconsTex;
                public Entry(String[] raw) {
                    List<ItemStack> stacks = new ArrayList<>();
                    for (String icon : raw) {
                        stacks.add(new ItemStack(Items.BONE, Integer.parseInt(icon)));
                    }
                    iconsTex = new ItemStack[stacks.size()];
                    int leaked = stacks.size();
                    System.out.println(leaked);
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Entry(new String[]{"1"});
                }
            }
        """)
        val negRes = run(neg, api)
        assertTrue(negRes.errors.any { "Entry" in it }, negRes.errors.joinToString("\n"))

        // Negative 2: mutated or returned own array field read inside the slice MUST refuse transport and fail closed.
        val negMut = temp.resolve("b5-neg-mut").createDirectories()
        put(negMut, "gradle.properties", "mod_id=example\n")
        put(negMut, "src/main/java/example/Entry.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class Entry {
                private final String[] icons;
                private final ItemStack[] iconsTex;
                public Entry(String[] input) {
                    this.icons = input;
                    List<ItemStack> stacks = new ArrayList<>();
                    for (String icon : icons) {
                        stacks.add(new ItemStack(Items.BONE, Integer.parseInt(icon)));
                    }
                    iconsTex = new ItemStack[stacks.size()];
                    for (int i = 0; i < stacks.size(); i++) {
                        iconsTex[i] = stacks.get(i);
                    }
                }
                public String[] getRaw() { return this.icons; }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Entry(new String[]{"1"});
                }
            }
        """)
        val negMutRes = run(negMut, api)
        assertTrue(negMutRes.errors.any { "Entry" in it }, negMutRes.errors.joinToString("\n"))
    }

    @Test fun `shaped recipe super result ItemStack is exempted while non-shaped subclass fails closed`() {
        val api = api("b1-shaped-api")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack {
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
                public ItemStack(ItemStack other) {}
            }
        """)
        put(api, "net/minecraft/world/item/crafting/CraftingBookCategory.java", "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC }")
        put(api, "net/minecraft/world/item/crafting/ShapedRecipePattern.java", "package net.minecraft.world.item.crafting; public class ShapedRecipePattern {}")
        put(api, "net/minecraft/world/item/crafting/ShapedRecipe.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public class ShapedRecipe {
                public ShapedRecipe(String group, CraftingBookCategory cat, ShapedRecipePattern pattern, ItemStack result) {}
            }
        """)
        val pos = temp.resolve("b1-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/MyShaped.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.ShapedRecipe;
            import net.minecraft.world.item.crafting.ShapedRecipePattern;
            public class MyShaped extends ShapedRecipe {
                public MyShaped(ShapedRecipePattern pattern, int count) {
                    super("g", CraftingBookCategory.MISC, pattern, new ItemStack(Items.BONE, count));
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new MyShaped(null, 1);
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))

        // Negative: unrelated base class calling super(..., new ItemStack(Items.BONE, count)) MUST still fail closed.
        val neg = temp.resolve("b1-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/Base.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            public class Base {
                public Base(String g, Object c, Object p, ItemStack result) {}
            }
        """)
        put(neg, "src/main/java/example/Other.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class Other extends Base {
                public Other(int count) {
                    super("g", null, null, new ItemStack(Items.BONE, count));
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Other(1);
                }
            }
        """)
        val negRes = run(neg, api)
        assertTrue(negRes.errors.any { "Other" in it }, negRes.errors.joinToString("\n"))
    }

    @Test fun `ItemStackHandler getStackInSlot override is followed rather than blaming base getter`() {
        val api = api("ish-api")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack {
                public static final ItemStack EMPTY = new ItemStack();
                public ItemStack() {}
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack copy() { return this; }
            }
        """)
        put(api, "net/neoforged/neoforge/items/IItemHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.item.ItemStack;
            public interface IItemHandler { ItemStack getStackInSlot(int slot); }
        """)
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.item.ItemStack;
            public class ItemStackHandler implements IItemHandler {
                public ItemStack getStackInSlot(int slot) { return ItemStack.EMPTY; }
            }
        """)
        val pos = temp.resolve("ish-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/CleanHandler.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.items.ItemStackHandler;
            public class CleanHandler extends ItemStackHandler {
                @Override public ItemStack getStackInSlot(int slot) { return ItemStack.EMPTY; }
            }
        """)
        put(pos, "src/main/java/example/Holder.java", """
            package example;
            import net.neoforged.neoforge.items.ItemStackHandler;
            public class Holder {
                public Holder(ItemStackHandler handler) { handler.getStackInSlot(0); }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Holder(new ItemStackHandler());
                }
            }
        """)
        val posRes = analyzeEarlyStacks(pos, api)
        assertTrue(posRes.errors().isEmpty(), posRes.errors().joinToString("\n"))

        val neg = temp.resolve("ish-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/BuildingHandler.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.neoforged.neoforge.items.ItemStackHandler;
            public class BuildingHandler extends ItemStackHandler {
                @Override public ItemStack getStackInSlot(int slot) { return new ItemStack(Items.BONE); }
            }
        """)
        put(neg, "src/main/java/example/Holder.java", """
            package example;
            import net.neoforged.neoforge.items.ItemStackHandler;
            public class Holder {
                public Holder(ItemStackHandler handler) { handler.getStackInSlot(0); }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new Holder(new ItemStackHandler());
                }
            }
        """)
        val negRes = analyzeEarlyStacks(neg, api)
        assertTrue(negRes.errors().any { "Holder" in it || "BuildingHandler" in it }, negRes.errors().joinToString("\n"))
    }

    @Test fun `direct MenuProvider createMenu is post-binding unless called directly pre-binding`() {
        val api = api("menu-ctor-api")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack { public ItemStack(net.minecraft.world.level.ItemLike item) {} }
        """)
        put(api, "net/minecraft/world/inventory/AbstractContainerMenu.java", "package net.minecraft.world.inventory; public class AbstractContainerMenu {}")
        put(api, "net/minecraft/world/entity/player/Inventory.java", "package net.minecraft.world.entity.player; public class Inventory {}")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player {}")
        put(api, "net/minecraft/world/inventory/MenuConstructor.java", """
            package net.minecraft.world.inventory;
            import net.minecraft.world.entity.player.Inventory;
            import net.minecraft.world.entity.player.Player;
            public interface MenuConstructor {
                AbstractContainerMenu createMenu(int id, Inventory inv, Player player);
            }
        """)
        put(api, "net/minecraft/world/MenuProvider.java", "package net.minecraft.world; public interface MenuProvider extends net.minecraft.world.inventory.MenuConstructor {}")
        val pos = temp.resolve("mc-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/MyItem.java", """
            package example;
            import net.minecraft.world.MenuProvider;
            import net.minecraft.world.entity.player.Inventory;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.inventory.AbstractContainerMenu;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class MyItem implements MenuProvider {
                static class MyMenu extends AbstractContainerMenu {
                    MyMenu() { new ItemStack(Items.BONE); }
                }
                @Override public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
                    return new MyMenu();
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))

        val neg = temp.resolve("mc-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/MyItem.java", """
            package example;
            import net.minecraft.world.MenuProvider;
            import net.minecraft.world.entity.player.Inventory;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.inventory.AbstractContainerMenu;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class MyItem implements MenuProvider {
                static class MyMenu extends AbstractContainerMenu {
                    MyMenu() { new ItemStack(Items.BONE); }
                }
                @Override public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
                    return new MyMenu();
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new MyItem().createMenu(0, null, null);
                }
            }
        """)
        val negRes = run(neg, api)
        assertTrue(negRes.errors.any { "MyMenu" in it || "MyItem" in it }, negRes.errors.joinToString("\n"))
    }

    @Test fun `SimpleEntityVisualizer factory supplier stored in private builder field is post-binding while escaping read fails closed`() {
        val api = api("viz-api")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack { public ItemStack(net.minecraft.world.level.ItemLike item) {} }
        """)
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T extends Entity> {}")
        put(api, "dev/engine_room/flywheel/api/visual/EntityVisual.java", "package dev.engine_room.flywheel.api.visual; public interface EntityVisual<T> {}")
        put(api, "dev/engine_room/flywheel/api/visualization/VisualizationContext.java", "package dev.engine_room.flywheel.api.visualization; public interface VisualizationContext {}")
        put(api, "dev/engine_room/flywheel/lib/visualization/SimpleEntityVisualizer.java", """
            package dev.engine_room.flywheel.lib.visualization;
            import dev.engine_room.flywheel.api.visual.EntityVisual;
            import dev.engine_room.flywheel.api.visualization.VisualizationContext;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntityType;
            public final class SimpleEntityVisualizer<T extends Entity> {
                public interface Factory<T extends Entity> {
                    EntityVisual<? super T> create(VisualizationContext ctx, T entity, float partial);
                }
                public SimpleEntityVisualizer(Factory<T> f, java.util.function.Predicate<T> p) {}
                public static <T extends Entity> Builder<T> builder(EntityType<T> type) { return null; }
                public static final class Builder<T extends Entity> {
                    public Builder<T> factory(Factory<T> f) { return this; }
                    public SimpleEntityVisualizer<T> apply() { return null; }
                }
            }
        """)
        put(api, "java/util/function/Supplier.java", "package java.util.function; public interface Supplier<T> { T get(); }")
        val pos = temp.resolve("viz-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/MyVisual.java", """
            package example;
            import dev.engine_room.flywheel.api.visual.EntityVisual;
            import dev.engine_room.flywheel.api.visualization.VisualizationContext;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class MyVisual implements EntityVisual<Entity> {
                public MyVisual(VisualizationContext ctx, Entity entity, float partial) {
                    new ItemStack(Items.BONE);
                }
            }
        """)
        put(pos, "src/main/java/example/MyBuilder.java", """
            package example;
            import dev.engine_room.flywheel.lib.visualization.SimpleEntityVisualizer;
            import java.util.function.Supplier;
            import net.minecraft.world.entity.Entity;
            public class MyBuilder {
                private Supplier<SimpleEntityVisualizer.Factory<Entity>> visualFactory;
                public MyBuilder visual(Supplier<SimpleEntityVisualizer.Factory<Entity>> f) {
                    this.visualFactory = f;
                    return this;
                }
                public void apply() {
                    var vf = this.visualFactory;
                    if (vf != null) {
                        SimpleEntityVisualizer.<Entity>builder(null).factory(vf.get()).apply();
                    }
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new MyBuilder().visual(() -> MyVisual::new).apply();
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))

        val neg = temp.resolve("viz-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/MyVisual.java", """
            package example;
            import dev.engine_room.flywheel.api.visual.EntityVisual;
            import dev.engine_room.flywheel.api.visualization.VisualizationContext;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class MyVisual implements EntityVisual<Entity> {
                public MyVisual(VisualizationContext ctx, Entity entity, float partial) {
                    new ItemStack(Items.BONE);
                }
            }
        """)
        put(neg, "src/main/java/example/MyBuilder.java", """
            package example;
            import dev.engine_room.flywheel.lib.visualization.SimpleEntityVisualizer;
            import java.util.function.Supplier;
            import net.minecraft.world.entity.Entity;
            public class MyBuilder {
                private Supplier<SimpleEntityVisualizer.Factory<Entity>> visualFactory;
                public MyBuilder visual(Supplier<SimpleEntityVisualizer.Factory<Entity>> f) {
                    this.visualFactory = f;
                    return this;
                }
                public void leak() {
                    this.visualFactory.get().create(null, null, 0f);
                }
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new MyBuilder().visual(() -> MyVisual::new).leak();
                }
            }
        """)
        val negRes = run(neg, api)
        assertTrue(negRes.errors.any { "MyVisual" in it }, negRes.errors.joinToString("\n"))
    }

    @Test fun `unique unscoped enclosing call resolves through JEI start while ambiguous overload fails closed`() {
        val api = api("unscoped-api")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack { public ItemStack(net.minecraft.world.level.ItemLike item) {} }
        """)
        put(api, "mezz/jei/api/IModPlugin.java", "package mezz.jei.api; public interface IModPlugin { default void registerCategories(Object reg) {} }")
        val pos = temp.resolve("unscoped-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/Cat.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class Cat {
                static final List<ItemStack> STACKS = new ArrayList<>();
                static { STACKS.add(new ItemStack(Items.BONE)); }
            }
        """)
        put(pos, "src/main/java/example/Plugin.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.function.Consumer;
            import java.util.function.Supplier;
            import mezz.jei.api.IModPlugin;
            public class Plugin implements IModPlugin {
                static class Builder<T> {
                    final List<Consumer<List<T>>> list = new ArrayList<>();
                    Builder<T> addConsumer(Consumer<List<T>> c) { list.add(c); return this; }
                    Builder<T> addItems(Supplier<List<T>> s) { return addConsumer(r -> { r.addAll(s.get()); }); }
                }
                @Override public void registerCategories(Object reg) {
                    new Builder<Object>().addItems(() -> List.of(Cat.STACKS));
                }
            }
        """)
        val posRes = run(pos, api)
        assertTrue(posRes.errors.isEmpty(), posRes.errors.joinToString("\n"))

        val neg = temp.resolve("unscoped-neg").createDirectories()
        put(neg, "gradle.properties", "mod_id=example\n")
        put(neg, "src/main/java/example/Cat.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class Cat {
                static final List<ItemStack> STACKS = new ArrayList<>();
                static { STACKS.add(new ItemStack(Items.BONE)); }
            }
        """)
        put(neg, "src/main/java/example/Plugin.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.function.Consumer;
            import java.util.function.Supplier;
            import mezz.jei.api.IModPlugin;
            public class Plugin implements IModPlugin {
                static class Builder<T> {
                    interface OtherConsumer<X> { void consume(X x); }
                    final List<Consumer<List<T>>> list = new ArrayList<>();
                    Builder<T> addConsumer(Consumer<List<T>> c) { list.add(c); return this; }
                    Builder<T> addConsumer(OtherConsumer<List<T>> c) { return this; }
                    Builder<T> addItems(Supplier<List<T>> s) { return addConsumer(r -> { r.addAll(s.get()); }); }
                }
                @Override public void registerCategories(Object reg) {
                    new Builder<Object>().addItems(() -> List.of(Cat.STACKS));
                }
            }
        """)
        val negRes = run(neg, api)
        assertTrue(negRes.errors.any { "Cat" in it }, negRes.errors.joinToString("\n"))
    }

    @Test fun `immediate library sink inside helper stays call-site-sensitive while deferred or escaping use fails closed`() {
        val api = api("imm-sink-api")
        val helperDef = """
            package example;
            import java.util.List;
            import java.util.Optional;
            import java.util.function.Consumer;
            public interface Helper {
                default void runIfPresent(Optional<Object> opt, Consumer<Object> action) {
                    opt.ifPresent(action);
                }
                default void forEachItem(List<Object> items, Consumer<Object> action) {
                    items.forEach(action);
                }
            }
        """
        val pos = temp.resolve("imm-sink-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/Helper.java", helperDef)
        put(pos, "src/main/java/example/Impl.java", "package example; public class Impl implements Helper {}")
        put(pos, "src/main/java/example/Totem.java", totem)
        put(pos, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); new Impl().runIfPresent(java.util.Optional.empty(), x -> {}); new Impl().forEachItem(java.util.List.of(), x -> {});"
        ))
        put(pos, "src/main/java/example/Boss.java", boss.format("").replace(
            "Drops.drop(this.level());",
            "new Impl().runIfPresent(java.util.Optional.of(this), x -> Totem.touch()); new Impl().forEachItem(java.util.List.of(this), x -> Totem.touch()); Drops.drop(this.level());"
        ))
        put(pos, "src/main/java/example/Drops.java", drops)
        val posRes = analyzeEarlyStacks(pos, api)
        assertTrue(posRes.errors().isEmpty(), posRes.errors().joinToString("\n"))

        // Negative A: deferred lambda inside helper breaks call-site sensitivity and must fail closed.
        val negDeferred = temp.resolve("imm-sink-neg-deferred").createDirectories()
        put(negDeferred, "gradle.properties", "mod_id=example\n")
        put(negDeferred, "src/main/java/example/Later.java", "package example; class Later { static final java.util.List<Runnable> LATER = new java.util.ArrayList<>(); }")
        put(negDeferred, "src/main/java/example/Helper.java", helperDef.replace("opt.ifPresent(action);", "Later.LATER.add(() -> opt.ifPresent(action));"))
        put(negDeferred, "src/main/java/example/Impl.java", "package example; public class Impl implements Helper {}")
        put(negDeferred, "src/main/java/example/Totem.java", totem)
        put(negDeferred, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); new Impl().runIfPresent(java.util.Optional.empty(), x -> {});"
        ))
        put(negDeferred, "src/main/java/example/Boss.java", boss.format("").replace(
            "Drops.drop(this.level());",
            "new Impl().runIfPresent(java.util.Optional.of(this), x -> Totem.touch()); Drops.drop(this.level());"
        ))
        put(negDeferred, "src/main/java/example/Drops.java", drops)
        val negDefRes = analyzeEarlyStacks(negDeferred, api)
        assertTrue(negDefRes.errors().any { "Totem" in it }, negDefRes.errors().joinToString("\n"))

        // Negative B: escaping override of interface default method must fail closed.
        val negEscape = temp.resolve("imm-sink-neg-escape").createDirectories()
        put(negEscape, "gradle.properties", "mod_id=example\n")
        put(negEscape, "src/main/java/example/Helper.java", helperDef)
        put(negEscape, "src/main/java/example/Impl.java", "package example; public class Impl implements Helper {}")
        put(negEscape, "src/main/java/example/LeakyImpl.java", """
            package example;
            import java.util.Optional;
            import java.util.function.Consumer;
            public class LeakyImpl implements Helper {
                static Consumer<Object> SAVED;
                @Override public void runIfPresent(Optional<Object> opt, Consumer<Object> action) {
                    SAVED = action;
                }
            }
        """)
        put(negEscape, "src/main/java/example/Totem.java", totem)
        put(negEscape, "src/main/java/example/Setup.java", setup.replace(
            "Boss.attributes();",
            "Boss.attributes(); LeakyImpl.SAVED.accept(null);"
        ))
        put(negEscape, "src/main/java/example/Boss.java", boss.format("").replace(
            "Drops.drop(this.level());",
            "new Impl().runIfPresent(java.util.Optional.of(this), x -> Totem.touch()); Drops.drop(this.level());"
        ))
        put(negEscape, "src/main/java/example/Drops.java", drops)
        val negEscRes = analyzeEarlyStacks(negEscape, api)
        assertTrue(negEscRes.errors().any { "Totem" in it }, negEscRes.errors().joinToString("\n"))
    }

    @Test fun `BlockBehaviour updateShape and updateIndirectNeighbourShapes are in-world callbacks unless called pre-binding`() {
        val api = api("block-shape-api")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { UP }")
        put(api, "net/minecraft/world/level/LevelAccessor.java", "package net.minecraft.world.level; public interface LevelAccessor {}")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.LevelAccessor;
            public abstract class BlockBehaviour {
                protected BlockState updateShape(BlockState state, Direction dir, BlockState neighbor, LevelAccessor level, BlockPos pos, BlockPos neighborPos) { return state; }
                protected void updateIndirectNeighbourShapes(BlockState state, LevelAccessor level, BlockPos pos, int flags, int recursionLeft) {}
            }
        """)
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}")
        val myBlock = """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            public class MyBlock extends Block {
                @Override protected BlockState updateShape(BlockState state, Direction dir, BlockState neighbor, LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
                    ShapeHolder.use();
                    return state;
                }
                @Override protected void updateIndirectNeighbourShapes(BlockState state, LevelAccessor level, BlockPos pos, int flags, int recursionLeft) {
                    IndirectHolder.use();
                }
            }
        """
        val shapeHolder = """
            package example;
            class ShapeHolder {
                static { Object s = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE); }
                static void use() {}
            }
        """
        val indirectHolder = """
            package example;
            class IndirectHolder {
                static { Object s = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE); }
                static void use() {}
            }
        """
        val pos = temp.resolve("block-shape-pos").createDirectories()
        put(pos, "gradle.properties", "mod_id=example\n")
        put(pos, "src/main/java/example/MyBlock.java", myBlock)
        put(pos, "src/main/java/example/ShapeHolder.java", shapeHolder)
        put(pos, "src/main/java/example/IndirectHolder.java", indirectHolder)
        put(pos, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) { new MyBlock(); }
            }
        """)
        val posRes = analyzeEarlyStacks(pos, api)
        assertTrue(posRes.errors().isEmpty(), posRes.errors().joinToString("\n"))

        // Negative A: direct pre-binding call to updateShape must fail closed.
        val negShape = temp.resolve("block-shape-neg-shape").createDirectories()
        put(negShape, "gradle.properties", "mod_id=example\n")
        put(negShape, "src/main/java/example/MyBlock.java", myBlock)
        put(negShape, "src/main/java/example/ShapeHolder.java", shapeHolder)
        put(negShape, "src/main/java/example/IndirectHolder.java", indirectHolder)
        put(negShape, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new MyBlock().updateShape(null, null, null, null, null, null);
                }
            }
        """)
        val negShapeRes = analyzeEarlyStacks(negShape, api)
        assertTrue(negShapeRes.errors().any { "ShapeHolder" in it }, negShapeRes.errors().joinToString("\n"))

        // Negative B: direct pre-binding call to updateIndirectNeighbourShapes must fail closed.
        val negIndirect = temp.resolve("block-shape-neg-indirect").createDirectories()
        put(negIndirect, "gradle.properties", "mod_id=example\n")
        put(negIndirect, "src/main/java/example/MyBlock.java", myBlock)
        put(negIndirect, "src/main/java/example/ShapeHolder.java", shapeHolder)
        put(negIndirect, "src/main/java/example/IndirectHolder.java", indirectHolder)
        put(negIndirect, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                @net.neoforged.bus.api.SubscribeEvent
                static void onAttr(net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent e) {
                    new MyBlock().updateIndirectNeighbourShapes(null, null, null, 0, 0);
                }
            }
        """)
        val negIndirectRes = analyzeEarlyStacks(negIndirect, api)
        assertTrue(negIndirectRes.errors().any { "IndirectHolder" in it }, negIndirectRes.errors().joinToString("\n"))
    }
}

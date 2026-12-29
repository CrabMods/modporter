package com.modporter.rules.fabric1182toforge1182

import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Synthetic Fabric and Forge classpaths for JUnit. These are not platform compatibility evidence. */
internal object FixtureSdks {
    private val game = mapOf(
        "javax.unbound.Transitive" to "public class Transitive {}",
        "unbound.external.Transitive" to "public class Transitive {}",
        "net.minecraft.resources.ResourceLocation" to "public record ResourceLocation(String namespace, String path) {}",
        "net.minecraft.core.Registry" to """
            public class Registry {
                public static Object ITEM;
                public static void register(Object key, net.minecraft.resources.ResourceLocation id, net.minecraft.world.item.Item item) {}
            }
        """,
        "net.minecraft.world.item.Item" to """
            public class Item {
                public Item(Properties p) {}
                public static class Properties { public Properties tab(CreativeModeTab tab) { return this; } }
                public Item setRegistryName(net.minecraft.resources.ResourceLocation id) { return this; }
            }
        """,
        "net.minecraft.world.item.ItemStack" to "public record ItemStack(Item item) {}",
        "net.minecraft.world.item.Items" to "public class Items { public static Item STICK, DIAMOND; }",
        "net.minecraft.world.item.CreativeModeTab" to """
            public abstract class CreativeModeTab {
                public static CreativeModeTab TAB_TOOLS;
                public final String label;
                public CreativeModeTab(String label) { this.label = label; }
                public abstract ItemStack makeIcon();
            }
        """,
        "net.minecraft.client.KeyMapping" to "public record KeyMapping(String key, int code, String category) {}",
        "net.minecraft.server.MinecraftServer" to "public class MinecraftServer { public int getPort() { return 0; } }",
        "net.minecraft.network.chat.Component" to "public interface Component { static Component literal(String s) { return null; } }",
        "net.minecraft.network.chat.TextComponent" to "public record TextComponent(String text) implements Component {}",
        "net.minecraft.network.FriendlyByteBuf" to "public record FriendlyByteBuf(Object buf) {}",
        "net.minecraft.network.Connection" to "public class Connection { public void send(Object packet) {} }",
        "net.minecraft.server.level.ServerPlayer" to "public class ServerPlayer { public net.minecraft.network.Connection connection; }",
        "net.minecraft.client.Minecraft" to """
            public class Minecraft {
                public static Minecraft getInstance() { return null; }
                public net.minecraft.network.Connection getConnection() { return null; }
            }
        """,
    )

    private val fabric = game + mapOf(
        "net.fabricmc.api.ModInitializer" to "public interface ModInitializer { void onInitialize(); }",
        "net.fabricmc.api.ClientModInitializer" to "public interface ClientModInitializer { void onInitializeClient(); }",
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents" to """
            public class ServerLifecycleEvents {
                public static ServerLifecycleEvents SERVER_STARTING, SERVER_STARTED, SERVER_STOPPING, SERVER_STOPPED;
                public void register(java.util.function.Consumer<net.minecraft.server.MinecraftServer> callback) {}
            }
        """,
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" to """
            public class ServerTickEvents {
                public static ServerTickEvents START_SERVER_TICK, END_SERVER_TICK;
                public void register(java.util.function.Consumer<net.minecraft.server.MinecraftServer> callback) {}
            }
        """,
        "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" to """
            public class ClientTickEvents {
                public static ClientTickEvents START_CLIENT_TICK, END_CLIENT_TICK;
                public void register(java.util.function.Consumer<net.minecraft.client.Minecraft> callback) {}
            }
        """,
        "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" to """
            public interface ItemTooltipCallback {
                ItemTooltipCallback EVENT = null;
                void onTooltip(Object stack, Object flags, java.util.List<Object> lines);
                default void register(ItemTooltipCallback callback) {}
            }
        """,
        "net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder" to """
            public class FabricItemGroupBuilder {
                public static net.minecraft.world.item.CreativeModeTab build(net.minecraft.resources.ResourceLocation id,
                    java.util.function.Supplier<net.minecraft.world.item.ItemStack> icon) { return null; }
            }
        """,
        "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper" to """
            public class KeyBindingHelper { public static void registerKeyBinding(net.minecraft.client.KeyMapping key) {} }
        """,
        "net.fabricmc.fabric.api.networking.v1.PacketByteBufs" to """
            public class PacketByteBufs { public static net.minecraft.network.FriendlyByteBuf create() { return null; } }
        """,
        "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" to """
            public class ServerPlayNetworking {
                public static void send(net.minecraft.server.level.ServerPlayer player,
                    net.minecraft.resources.ResourceLocation key, net.minecraft.network.FriendlyByteBuf data) {}
            }
        """,
        "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" to """
            public class ClientPlayNetworking {
                public static void send(net.minecraft.resources.ResourceLocation key, net.minecraft.network.FriendlyByteBuf data) {}
            }
        """,
    )

    // Separate named universes. An official SDK never contains the Yarn alternatives.
    private val yarnFabric = fabric.filterKeys {
        it.startsWith("net.fabricmc.api.") || it.endsWith(".ItemTooltipCallback") ||
            it == "unbound.external.Transitive" || it == "javax.unbound.Transitive"
    } + mapOf(
        "net.minecraft.client.option.KeyBinding" to "public record KeyBinding(String key, int code, String category) {}",
        "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper" to """
            public class KeyBindingHelper {
                public static void registerKeyBinding(net.minecraft.client.option.KeyBinding key) {}
            }
        """,
        "net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder" to """
            public class FabricItemGroupBuilder {
                public static net.minecraft.item.ItemGroup build(net.minecraft.util.Identifier id,
                    java.util.function.Supplier<net.minecraft.item.ItemStack> icon) { return null; }
            }
        """,
        "net.minecraft.util.Identifier" to "public record Identifier(String namespace, String path) {}",
        "net.minecraft.util.registry.Registry" to """
            public class Registry {
                public static Object ITEM;
                public static void register(Object key, net.minecraft.util.Identifier id, net.minecraft.item.Item item) {}
            }
        """,
        "net.minecraft.item.ItemGroup" to "public class ItemGroup { public static ItemGroup TOOLS; }",
        "net.minecraft.item.Item" to """
            public class Item {
                public Item(Settings s) {}
                public static class Settings { public Settings group(ItemGroup group) { return this; } }
            }
        """,
        "net.fabricmc.fabric.api.item.v1.FabricItemSettings" to "public class FabricItemSettings extends net.minecraft.item.Item.Settings {}",
        "net.minecraft.item.Items" to "public class Items { public static Item DIAMOND; }",
        "net.minecraft.item.ItemStack" to "public record ItemStack(Item item) {}",
        "net.minecraft.text.LiteralText" to "public record LiteralText(String text) {}",
        "net.minecraft.text.Text" to "public interface Text { static Text literal(String s) { return null; } }",
    )

    private val forge = game + mapOf(
        "net.minecraft.world.item.Item" to """
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.event.RegistryEvent;
            public class Item {
                public ResourceLocation key;
                public Item(Properties p) {
                    RegistryEvent.constructItem(p.tab);
                }
                public static class Properties {
                    private CreativeModeTab tab;
                    public Properties tab(CreativeModeTab tab) { this.tab = tab; return this; }
                }
                public Item setRegistryName(ResourceLocation id) { key = id; return this; }
            }
        """,
        "net.minecraftforge.fml.common.Mod" to """
            public @interface Mod {
                String value();
                @interface EventBusSubscriber {
                    String modid();
                    Bus bus();
                    net.minecraftforge.api.distmarker.Dist[] value();
                    enum Bus { MOD }
                }
            }
        """,
        "net.minecraftforge.api.distmarker.Dist" to "public enum Dist { CLIENT }",
        "net.minecraftforge.eventbus.api.SubscribeEvent" to "public @interface SubscribeEvent {}",
        "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent" to """
            public class FMLClientSetupEvent { public void enqueueWork(Runnable work) {} }
        """,
        "net.minecraftforge.eventbus.api.IEventBus" to """
            public interface IEventBus {
                <T> void addListener(java.util.function.Consumer<T> listener);
                <T> void addGenericListener(Class<?> owner, java.util.function.Consumer<T> listener);
            }
        """,
        "net.minecraftforge.common.MinecraftForge" to """
            public class MinecraftForge { public static net.minecraftforge.eventbus.api.IEventBus EVENT_BUS; }
        """,
        "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext" to """
            import java.util.function.Consumer;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent.Register;
            import net.minecraftforge.eventbus.api.IEventBus;
            public class FMLJavaModLoadingContext implements IEventBus {
                private static final FMLJavaModLoadingContext INSTANCE = new FMLJavaModLoadingContext();
                private final java.util.List<Consumer<Register<Item>>> listeners = new java.util.ArrayList<>();
                public static FMLJavaModLoadingContext get() { return INSTANCE; }
                public IEventBus getModEventBus() { return this; }
                public <T> void addListener(Consumer<T> listener) { throw new UnsupportedOperationException(); }
                @SuppressWarnings("unchecked")
                public <T> void addGenericListener(Class<?> owner, Consumer<T> listener) {
                    if (owner != Item.class) throw new IllegalArgumentException("Expected Item listener");
                    listeners.add(event -> listener.accept((T) event));
                }
                public void post(Register<Item> event) { listeners.forEach(listener -> listener.accept(event)); }
            }
        """,
        "net.minecraftforge.event.TickEvent" to """
            public class TickEvent {
                public enum Phase { START, END }
                public Phase phase;
                public static class ClientTickEvent extends TickEvent {}
                public static class ServerTickEvent extends TickEvent {
                }
            }
        """,
        "net.minecraftforge.event.entity.player.ItemTooltipEvent" to """
            public class ItemTooltipEvent {
                public Object getItemStack() { return null; }
                public Object getFlags() { return null; }
                public java.util.List<Object> getToolTip() { return null; }
            }
        """,
        "io.netty.buffer.Unpooled" to "public class Unpooled { public static Object buffer() { return null; } }",
        "net.minecraftforge.server.ServerLifecycleHooks" to """
            public class ServerLifecycleHooks { public static net.minecraft.server.MinecraftServer getCurrentServer() { return null; } }
        """,
        "net.minecraftforge.event.RegistryEvent" to """
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            public class RegistryEvent {
                public static final java.util.List<String> trace = new java.util.ArrayList<>();
                private static boolean frozen = true;
                public static void constructItem(CreativeModeTab tab) {
                    if (frozen) throw new IllegalStateException("Item registry is frozen");
                    trace.add("construct:" + (tab == null ? "plain" : tab.label));
                }
                public static void postItems() {
                    frozen = false;
                    try {
                        FMLJavaModLoadingContext.get().post(new Register<Item>());
                    } finally {
                        frozen = true;
                    }
                }
                public static class Register<T> {
                    public Register<T> getRegistry() { return this; }
                    public void register(T item) {
                        if (frozen) throw new IllegalStateException("Item registry is frozen");
                        var key = ((Item) item).key;
                        trace.add("register:" + key.namespace() + ":" + key.path());
                    }
                }
            }
        """,
        "net.minecraftforge.client.ClientRegistry" to """
            public class ClientRegistry { public static void registerKeyBinding(net.minecraft.client.KeyMapping key) {} }
        """,
    ) + listOf("Starting", "Started", "Stopping", "Stopped").associate { phase ->
        "net.minecraftforge.event.server.Server${phase}Event" to
            "public class Server${phase}Event { public net.minecraft.server.MinecraftServer getServer() { return null; } }"
    } + listOf("Clientbound", "Serverbound").associate { side ->
        "net.minecraft.network.protocol.game.${side}CustomPayloadPacket" to
            "public record ${side}CustomPayloadPacket(net.minecraft.resources.ResourceLocation id, net.minecraft.network.FriendlyByteBuf buf) {}"
    }

    fun create(root: Path, context: MigrationContext, omit: String? = null, yarn: Boolean = false): SdkPair {
        fun jar(name: String, entries: Map<String, String>): String {
            val classes = Files.createDirectories(root.resolve("$name-classes"))
            val sources = entries.map { (fqcn, text) ->
                val file = root.resolve(name).resolve(fqcn.replace('.', '/') + ".java")
                Files.createDirectories(file.parent)
                Files.writeString(file, "package ${fqcn.substringBeforeLast('.')};\n$text")
            }
            val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
            compiler.getStandardFileManager(null, null, Charsets.UTF_8).use { manager ->
                manager.setLocationFromPaths(StandardLocation.CLASS_PATH, emptyList<Path>())
                manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
                val options = listOf("-proc:none", "--release", "17", "-d", classes.toString())
                check(compiler.getTask(null, manager, null, options, null, manager.getJavaFileObjectsFromPaths(sources)).call())
            }
            val path = root.resolve("$name.jar")
            JarOutputStream(Files.newOutputStream(path)).use { out ->
                Files.walk(classes).use { files ->
                    files.filter { Files.isRegularFile(it) }.sorted().forEach {
                        out.putNextEntry(JarEntry(classes.relativize(it).joinToString("/")))
                        Files.copy(it, out)
                        out.closeEntry()
                    }
                }
            }
            val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
            return """{"path":"$name.jar","sha256":"$hash"}"""
        }
        val lock = Files.writeString(root.resolve("sdk.json"), """
            {"schema":"modporter.sdk-pair.v1","route":"${context.route.id}",
             "source":${jar("fabric", if (yarn) yarnFabric else fabric)},"target":${jar("forge", forge.filterKeys { it != omit })},
             "sourceClasspath":[],"targetClasspath":[]}
        """.trimIndent())
        val tables = java.util.Properties()
        requireNotNull(FixtureSdks::class.java.getResourceAsStream("fixture-tables.properties")).use { tables.load(it) }
        for (name in tables.stringPropertyNames()) {
            Files.write(root.resolve(name), java.util.Base64.getDecoder().decode(tables.getProperty(name)))
        }
        return requireNotNull(SdkPair.resolve(lock, context))
    }
}

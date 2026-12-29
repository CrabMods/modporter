package com.modporter.rules.fabric1201toforge1201

import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/** Small disjoint type universes for JUnit. These are not platform compatibility evidence. */
internal object FixtureSdks {
    private val fabric = mapOf(
        "org.spongepowered.asm.mixin.Mixin" to "public @interface Mixin { Class<?>[] value(); }",
        "net.fabricmc.api.ModInitializer" to "public interface ModInitializer { void onInitialize(); }",
        "net.fabricmc.api.ClientModInitializer" to "public interface ClientModInitializer { void onInitializeClient(); }",
        "net.minecraft.item.Item" to "public class Item { public Item(Settings s) {} public static class Settings {} }",
        "net.minecraft.item.ItemGroups" to "public class ItemGroups { public static Object INGREDIENTS; }",
        "net.minecraft.item.Items" to "public class Items { public static Object DIAMOND, STICK; }",
        "net.minecraft.util.Identifier" to "public class Identifier { public Identifier(String a, String b) {} }",
        "net.minecraft.registry.Registries" to "public class Registries { public static Object ITEM; }",
        "net.minecraft.registry.Registry" to "public class Registry { public static void register(Object a, Object b, Object c) {} }",
        "net.minecraft.text.Text" to "public class Text { public static Text literal(String s) { return null; } }",
        "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents" to """
            public class ItemGroupEvents {
                public static ItemGroupEvents modifyEntriesEvent(Object key) { return null; }
                public void register(java.util.function.Consumer<java.util.List<Object>> event) {}
            }
        """,
        "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" to """
            public interface ItemTooltipCallback {
                void call(Object stack, Object flags, java.util.List<Object> lines);
                Event EVENT = new Event();
                class Event { public void register(ItemTooltipCallback callback) {} }
            }
        """
    )

    private val forge = mapOf(
        "org.spongepowered.asm.mixin.Mixin" to "public @interface Mixin { Class<?>[] value(); }",
        "net.minecraft.server.MinecraftServer" to "public class MinecraftServer { public int getPort() { return 0; } }",
        "net.minecraftforge.event.server.ServerStartedEvent" to
            "public interface ServerStartedEvent { net.minecraft.server.MinecraftServer getServer(); }",
        "net.minecraftforge.event.TickEvent" to """
            public class TickEvent {
                public enum Phase { START, END }
                public Phase phase;
                public static class ClientTickEvent extends TickEvent {}
                public static class ServerTickEvent extends TickEvent {
                    public net.minecraft.server.MinecraftServer getServer() { return null; }
                }
            }
        """,
        "net.minecraft.client.KeyMapping" to "public class KeyMapping { public KeyMapping(String a, int b, String c) {} }",
        "net.minecraftforge.client.event.RegisterKeyMappingsEvent" to
            "public interface RegisterKeyMappingsEvent { void register(net.minecraft.client.KeyMapping key); }",
        "net.minecraft.client.Minecraft" to """
            public class Minecraft {
                public static Minecraft getInstance() { return null; }
                public net.minecraft.server.level.ServerPlayer.Connection getConnection() { return null; }
            }
        """,
        "net.minecraft.server.level.ServerPlayer" to """
            public class ServerPlayer {
                public Connection connection;
                public interface Connection { void send(Object packet); }
            }
        """,
        "io.netty.buffer.Unpooled" to "public class Unpooled { public static Object buffer() { return null; } }",
        "net.minecraft.network.FriendlyByteBuf" to "public class FriendlyByteBuf { public FriendlyByteBuf(Object buf) {} }",
        "net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket" to
            "public class ClientboundCustomPayloadPacket { public ClientboundCustomPayloadPacket(Object id, Object buf) {} }",
        "net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket" to
            "public class ServerboundCustomPayloadPacket { public ServerboundCustomPayloadPacket(Object id, Object buf) {} }",
        "net.minecraft.world.item.Item" to """
            public class Item {
                public static boolean registryOpen;
                public static int constructions;
                public final int sequence;
                public Item(Properties p) {
                    sequence = ++constructions;
                    if (!registryOpen) throw new IllegalStateException("Registry is already frozen");
                }
                public static class Properties {}
            }
        """,
        "net.minecraft.world.item.CreativeModeTabs" to "public class CreativeModeTabs { public static Object INGREDIENTS; }",
        "net.minecraft.world.item.Items" to "public class Items { public static Object DIAMOND, STICK; }",
        "net.minecraft.resources.ResourceLocation" to """
            public class ResourceLocation {
                private final String id;
                private ResourceLocation(String id) { this.id = id; }
                public static ResourceLocation fromNamespaceAndPath(String a, String b) { return new ResourceLocation(a + ":" + b); }
                public String toString() { return id; }
            }
        """,
        "net.minecraft.core.registries.BuiltInRegistries" to "public class BuiltInRegistries { public static Object ITEM; }",
        "net.minecraft.core.registries.Registries" to "public class Registries { public static final Object ITEM = new Object(); }",
        "net.minecraft.core.Registry" to "public class Registry { public static void register(Object a, Object b, Object c) {} }",
        "net.minecraft.network.chat.Component" to "public class Component { public static Component literal(String s) { return null; } }",
        "net.minecraftforge.fml.common.Mod" to """
            public @interface Mod {
                String value();
                @interface EventBusSubscriber {
                    String modid();
                    net.minecraftforge.api.distmarker.Dist value();
                    Bus bus();
                    enum Bus { MOD }
                }
            }
        """,
        "net.minecraftforge.api.distmarker.Dist" to "public enum Dist { CLIENT }",
        "net.minecraftforge.eventbus.api.SubscribeEvent" to "public @interface SubscribeEvent {}",
        "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent" to
            "public class FMLClientSetupEvent { public void enqueueWork(Runnable r) {} }",
        "net.minecraftforge.eventbus.api.IEventBus" to
            "public interface IEventBus { <T> void addListener(java.util.function.Consumer<T> listener); }",
        "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext" to """
            public interface FMLJavaModLoadingContext { net.minecraftforge.eventbus.api.IEventBus getModEventBus(); }
        """,
        "net.minecraftforge.common.MinecraftForge" to """
            public class MinecraftForge { public static net.minecraftforge.eventbus.api.IEventBus EVENT_BUS; }
        """,
        "net.minecraftforge.registries.RegisterEvent" to """
            public interface RegisterEvent { void register(Object key, Object id, java.util.function.Supplier<Object> item); }
        """,
        "net.minecraftforge.event.BuildCreativeModeTabContentsEvent" to """
            public interface BuildCreativeModeTabContentsEvent { Object getTabKey(); void accept(Object value); }
        """,
        "net.minecraftforge.event.entity.player.ItemTooltipEvent" to """
            public interface ItemTooltipEvent { Object getItemStack(); Object getFlags(); java.util.List<Object> getToolTip(); }
        """
    )

    fun create(root: Path, context: MigrationContext, mappingEdit: (String) -> String = { it }, omit: String? = null): SdkPair {
        fun jar(name: String, entries: Map<String, String>): String {
            val classes = Files.createDirectories(root.resolve("$name-classes"))
            val sources = entries.map { (fqcn, text) ->
                val file = root.resolve(name).resolve(fqcn.replace('.', '/') + ".java")
                Files.createDirectories(file.parent)
                Files.writeString(file, "package ${fqcn.substringBeforeLast('.')};\n$text")
            }
            val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
            compiler.getStandardFileManager(null, null, Charsets.UTF_8).use { manager ->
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
        val source = jar("fabric", fabric)
        val target = jar("forge", forge.filterKeys { it != omit })
        val table = root.resolve("names.jar")
        val tiny = """
            tiny 2 0 yarn mojang
            c net/minecraft/item/Item net/minecraft/world/item/Item
            c net/minecraft/item/Item${'$'}Settings net/minecraft/world/item/Item${'$'}Properties
            c net/minecraft/item/ItemGroups net/minecraft/world/item/CreativeModeTabs
             f Ljava/lang/Object; INGREDIENTS INGREDIENTS
            c net/minecraft/item/Items net/minecraft/world/item/Items
             f Ljava/lang/Object; DIAMOND DIAMOND
            c net/minecraft/util/Identifier net/minecraft/resources/ResourceLocation
            c net/minecraft/registry/Registries net/minecraft/core/registries/BuiltInRegistries
             f Ljava/lang/Object; ITEM ITEM
            c net/minecraft/registry/Registry net/minecraft/core/Registry
             m (Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V register register
            c net/minecraft/text/Text net/minecraft/network/chat/Component
             m (Ljava/lang/String;)Lnet/minecraft/text/Text; literal literal
        """.trimIndent().replace(' ', '\t')
        fun sha(path: Path) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
        JarOutputStream(Files.newOutputStream(table)).use { out ->
            fun entry(name: String, data: String) {
                out.putNextEntry(JarEntry("META-INF/modporter/1.20.1/$name"))
                out.write(data.toByteArray())
                out.closeEntry()
            }
            entry("names.tiny", mappingEdit(tiny))
            entry("pair", "1.20.1+build.10\n${sha(root.resolve("fabric.jar"))}\n${sha(root.resolve("forge.jar"))}\n")
        }
        val mapping = """{"path":"names.jar","sha256":"${sha(table)}"}"""
        val lock = Files.writeString(root.resolve("sdk.json"), """
            {"schema":"modporter.sdk-pair.v1","route":"${context.route.id}",
             "source":$source,"target":$target,
             "sourceClasspath":[$mapping],"targetClasspath":[$mapping]}
        """.trimIndent())
        return requireNotNull(SdkPair.resolve(lock, context))
    }
}

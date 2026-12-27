package com.modporter.rules.forge1165tofabric1165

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
    private val forge = mapOf(
        "net.minecraftforge.fml.common.Mod" to """
            public @interface Mod {
                String value();
                @interface EventBusSubscriber {
                    String modid();
                    Bus bus();
                    net.minecraftforge.api.distmarker.Dist[] value() default {};
                    enum Bus { FORGE, MOD }
                }
            }
        """,
        "net.minecraftforge.api.distmarker.Dist" to "public enum Dist { CLIENT, DEDICATED_SERVER }",
        "net.minecraftforge.eventbus.api.SubscribeEvent" to "public @interface SubscribeEvent { boolean receiveCanceled() default false; }",
        "net.minecraftforge.eventbus.api.IEventBus" to "public interface IEventBus { <T> void addListener(java.util.function.Consumer<T> listener); }",
        "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent" to "public class FMLCommonSetupEvent { public void enqueueWork(Runnable r) {} }",
        "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext" to """
            public class FMLJavaModLoadingContext {
                public static FMLJavaModLoadingContext get() { return null; }
                public net.minecraftforge.eventbus.api.IEventBus getModEventBus() { return null; }
            }
        """,
        "net.minecraftforge.registries.ForgeRegistries" to """
            public class ForgeRegistries { public static Object ITEMS, BLOCKS; }
        """,
        "net.minecraftforge.fml.RegistryObject" to "public interface RegistryObject<T> { T get(); }",
        "net.minecraftforge.registries.DeferredRegister" to """
            public class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(Object key, String name) { return null; }
                public net.minecraftforge.fml.RegistryObject<T> register(String name, java.util.function.Supplier<T> factory) { return null; }
                public void register(net.minecraftforge.eventbus.api.IEventBus bus) {}
            }
        """,
        "net.minecraft.item.Item" to "public class Item { public Item(Properties p) {} public static class Properties {} }",
        "net.minecraft.block.Block" to "public class Block { public Block(net.minecraft.block.AbstractBlock.Properties p) {} }",
        "net.minecraft.block.material.Material" to "public class Material { public static Material ROCK; }",
        "net.minecraft.block.AbstractBlock" to """
            public class AbstractBlock { public static class Properties { public static Properties create(net.minecraft.block.material.Material material) { return null; } } }
        """,
        "net.minecraftforge.fml.event.server.FMLServerStartedEvent" to "public class FMLServerStartedEvent { public Object getServer() { return null; } }",
        "net.minecraftforge.event.TickEvent" to """
            public class TickEvent {
                public enum Phase { START, END }
                public Phase phase;
                public static class ServerTickEvent extends TickEvent {}
                public static class ClientTickEvent extends TickEvent {}
            }
        """,
        "net.minecraftforge.event.entity.player.PlayerInteractEvent" to """
            public class PlayerInteractEvent {
                public Object getWorld() { return null; }
                public Object getHand() { return null; }
                public Object getPlayer() { return null; }
                public Object getItemStack() { return null; }
                public void setCanceled(boolean value) {}
                public static class RightClickBlock extends PlayerInteractEvent { public Object getHitVec() { return null; } }
                public static class RightClickItem extends PlayerInteractEvent {}
            }
        """,
        "net.minecraftforge.event.RegisterCommandsEvent" to """
            public class RegisterCommandsEvent {
                public Dispatcher getDispatcher() { return null; }
                public static class Dispatcher { public void register(Object node) {} }
            }
        """,
        "net.minecraft.command.CommandSource" to "public class CommandSource {}",
        "com.mojang.brigadier.context.CommandContext" to "public class CommandContext<S> {}",
        "com.mojang.brigadier.builder.ArgumentBuilder" to """
            public class ArgumentBuilder<S> {
                public ArgumentBuilder<S> executes(
                    java.util.function.ToIntFunction<com.mojang.brigadier.context.CommandContext<S>> run) { return null; }
            }
        """,
        "net.minecraft.command.Commands" to """
            public class Commands {
                public static com.mojang.brigadier.builder.ArgumentBuilder<CommandSource> literal(String value) { return null; }
            }
        """,
        "net.minecraft.client.settings.KeyBinding" to """
            public class KeyBinding {
                public KeyBinding(String a, int b, String c) {}
                public boolean isPressed() { return false; }
                public boolean isKeyDown() { return false; }
            }
        """,
        "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent" to "public class FMLClientSetupEvent {}",
        "net.minecraftforge.fml.client.registry.ClientRegistry" to """
            public class ClientRegistry {
                public static void registerKeyBinding(net.minecraft.client.settings.KeyBinding key) {}
            }
        """,
        "net.minecraftforge.event.entity.player.ItemTooltipEvent" to """
            public class ItemTooltipEvent { public java.util.List<Object> getToolTip() { return null; } }
        """,
        "net.minecraft.util.text.StringTextComponent" to "public class StringTextComponent { public StringTextComponent(String text) {} }",
        "net.minecraftforge.fml.network.simple.SimpleChannel" to "public class SimpleChannel {}",
        "net.minecraftforge.common.capabilities.Capability" to "public class Capability<T> {}",
        "net.minecraftforge.event.world.WorldEvent" to "public class WorldEvent {}"
    )

    private fun command(name: String) = """
        public class $name {
            public static $name literal(String value) { return null; }
            public $name executes(java.util.function.ToIntFunction<Object> run) { return null; }
        }
    """

    private fun callback(name: String, field: String, signature: String, extra: String = "") = """
        public class $name {
            public static final $name $field = new $name();
            public interface Listener { $signature; }
            public void register(Listener listener) {}
            $extra
        }
    """

    private val fabric = mapOf(
        "net.fabricmc.api.ModInitializer" to "public interface ModInitializer { void onInitialize(); }",
        "net.fabricmc.api.ClientModInitializer" to "public interface ClientModInitializer { void onInitializeClient(); }",
        "net.minecraft.item.Item" to "public class Item { public Item(Settings settings) {} public static class Settings {} }",
        "net.minecraft.block.Block" to "public class Block { public Block(AbstractBlock.Settings settings) {} }",
        "net.minecraft.block.AbstractBlock" to """
            public class AbstractBlock { public static class Settings { public static Settings of(Material material) { return null; } } }
        """,
        "net.minecraft.block.Material" to "public class Material { public static Material STONE; }",
        "net.minecraft.util.registry.Registry" to """
            public class Registry { public static Object ITEM, BLOCK; public static <T> T register(Object r, net.minecraft.util.Identifier id, T value) { return value; } }
        """,
        "net.minecraft.util.Identifier" to "public class Identifier { public Identifier(String id, String path) {} }",
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents" to
            callback("ServerLifecycleEvents", "SERVER_STARTED", "void started(Object server)"),
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" to
            callback("ServerTickEvents", "END_SERVER_TICK", "void tick(Object server)"),
        "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" to
            callback("ClientTickEvents", "START_CLIENT_TICK", "void tick(Object client)"),
        "net.fabricmc.fabric.api.event.player.UseBlockCallback" to callback("UseBlockCallback", "EVENT",
            "net.minecraft.util.ActionResult use(Object player, Object world, Object hand, Object hit)"),
        "net.fabricmc.fabric.api.event.player.UseItemCallback" to callback("UseItemCallback", "EVENT",
            "net.minecraft.util.TypedActionResult use(Player player, Object world, Object hand)",
            "public static class Player { public Object getStackInHand(Object hand) { return null; } }"),
        "net.minecraft.util.ActionResult" to "public enum ActionResult { PASS }",
        "net.minecraft.util.TypedActionResult" to "public class TypedActionResult { public static TypedActionResult pass(Object s) { return null; } }",
        "net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback" to callback("CommandRegistrationCallback", "EVENT",
            "void register(Dispatcher dispatcher, boolean dedicated)",
            "public static class Dispatcher { public void register(Object node) {} }"),
        "net.minecraft.server.command.CommandManager" to command("CommandManager"),
        JavaMigration.YARN_KEY to """
            public class KeyBinding {
                public KeyBinding(String a, int b, String c) {}
                public boolean wasPressed() { return false; }
                public boolean isPressed() { return false; }
            }
        """,
        "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper" to """
            public class KeyBindingHelper { public static ${JavaMigration.YARN_KEY} registerKeyBinding(${JavaMigration.YARN_KEY} key) { return key; } }
        """,
        "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" to
            callback("ItemTooltipCallback", "EVENT", "void tooltip(Object stack, Object flags, java.util.List<Object> lines)"),
        "net.minecraft.text.LiteralText" to "public class LiteralText { public LiteralText(String text) {} }"
    )

    fun create(root: Path, context: MigrationContext, omit: String? = null): SdkPair {
        fun jar(name: String, entries: Map<String, String>): String {
            val classes = Files.createDirectories(root.resolve("$name-classes"))
            val sources = entries.map { (fqcn, text) ->
                val file = root.resolve(name).resolve(fqcn.replace('.', '/') + ".java")
                Files.createDirectories(file.parent)
                Files.writeString(file, "package ${fqcn.substringBeforeLast('.')};\n$text")
            }
            val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
            compiler.getStandardFileManager(null, null, Charsets.UTF_8).use { manager ->
                val options = listOf("-proc:none", "--release", "8", "-d", classes.toString())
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
             "source":${jar("forge", forge)},"target":${jar("fabric", fabric.filterKeys { it != omit })},
             "sourceClasspath":[],"targetClasspath":[]}
        """.trimIndent())
        return requireNotNull(SdkPair.resolve(lock, context))
    }
}

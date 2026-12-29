package com.modporter.rules.forge1192tofabric1192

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

/** Small disjoint type universes for JUnit. These are not platform compatibility evidence. */
internal object FixtureSdks {
    private val dispatcher = "com.mojang.brigadier.CommandDispatcher" to
        "public class CommandDispatcher { public void register(Object node) {} }"

    private val forge = mapOf(
        dispatcher,
        "net.minecraft.unreviewed.SharedName" to "public class SharedName {}",
        "com.mojang.brigadier.builder.LiteralArgumentBuilder" to """
            public class LiteralArgumentBuilder {
                public LiteralArgumentBuilder executes(java.util.function.ToIntFunction<Object> run) { return this; }
            }
        """,
        "javax.unbound.Transitive" to "public class Transitive {}",
        "unbound.external.Transitive" to "public class Transitive {}",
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
        "net.minecraftforge.eventbus.api.IEventBus" to "public interface IEventBus {}",
        "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext" to """
            public class FMLJavaModLoadingContext {
                public static FMLJavaModLoadingContext get() { return null; }
                public net.minecraftforge.eventbus.api.IEventBus getModEventBus() { return null; }
            }
        """,
        "net.minecraftforge.registries.ForgeRegistries" to """
            public class ForgeRegistries { public static Object ITEMS, BLOCKS; }
        """,
        "net.minecraftforge.registries.RegistryObject" to "public interface RegistryObject<T> { T get(); }",
        "net.minecraftforge.registries.DeferredRegister" to """
            public class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(Object key, String name) { return null; }
                public RegistryObject<T> register(String name, java.util.function.Supplier<T> factory) { return null; }
                public void register(net.minecraftforge.eventbus.api.IEventBus bus) {}
            }
        """,
        "net.minecraft.world.item.Item" to "public class Item { public static int unreviewed() { return 1; } public Item(Properties p) {} public static class Properties {} }",
        "net.minecraft.world.level.block.Block" to "public class Block { public Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties p) {} }",
        "net.minecraft.world.level.material.Material" to "public enum Material { STONE, WOOD, GLASS, METAL, ICE }",
        "net.minecraft.world.level.block.state.BlockBehaviour" to """
            public class BlockBehaviour {
                public static class Properties {
                    public static Properties of(net.minecraft.world.level.material.Material material) { return null; }
                }
            }
        """,
        "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent" to "public class FMLCommonSetupEvent {}",
        "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent" to "public class FMLClientSetupEvent {}",
        "net.minecraftforge.event.server.ServerStartingEvent" to "public class ServerStartingEvent { public Object getServer() { return null; } }",
        "net.minecraftforge.event.server.ServerStoppingEvent" to "public class ServerStoppingEvent { public Object getServer() { return null; } }",
        "net.minecraftforge.event.server.ServerStoppedEvent" to "public class ServerStoppedEvent { public Object getServer() { return null; } }",
        "net.minecraftforge.event.server.ServerStartedEvent" to "public class ServerStartedEvent { public Object getServer() { return null; } }",
        "net.minecraftforge.event.TickEvent" to """
            public class TickEvent {
                public enum Phase { START, END }
                public Phase phase;
                public static class ServerTickEvent extends TickEvent { public Object getServer() { return null; } }
                public static class ClientTickEvent extends TickEvent {}
            }
        """,
        "net.minecraftforge.event.entity.player.PlayerInteractEvent" to """
            public class PlayerInteractEvent {
                public Object getHand() { return null; }
                public Object getLevel() { return null; }
                public Object getEntity() { return null; }
                public Object getItemStack() { return null; }
                public void setCanceled(boolean value) {}
                public static class RightClickBlock extends PlayerInteractEvent { public Object getHitVec() { return null; } }
                public static class RightClickItem extends PlayerInteractEvent {}
            }
        """,
        "net.minecraftforge.event.RegisterCommandsEvent" to """
            public class RegisterCommandsEvent {
                public Object getBuildContext() { return null; }
                public Object getCommandSelection() { return null; }
                public com.mojang.brigadier.CommandDispatcher getDispatcher() { return null; }
            }
        """,
        "net.minecraft.commands.Commands" to command("Commands"),
        "net.minecraft.client.KeyMapping" to "public class KeyMapping { public KeyMapping(String a, int b, String c) {} }",
        "net.minecraftforge.client.event.RegisterKeyMappingsEvent" to """
            public class RegisterKeyMappingsEvent { public void register(net.minecraft.client.KeyMapping key) {} }
        """,
        "net.minecraftforge.client.event.EntityRenderersEvent" to """
            public class EntityRenderersEvent {
                public static class RegisterRenderers {
                    public void registerEntityRenderer(Object type, java.util.function.Function<net.minecraft.client.renderer.entity.EntityRendererProvider.Context, Object> factory) {}
                }
            }
        """,
        "net.minecraft.world.entity.EntityType" to "public class EntityType { public static EntityType SNOWBALL; }",
        "net.minecraft.client.renderer.entity.EntityRendererProvider" to "public interface EntityRendererProvider { class Context {} }",
        "net.minecraft.client.renderer.entity.ThrownItemRenderer" to
            "public class ThrownItemRenderer { public ThrownItemRenderer(net.minecraft.client.renderer.entity.EntityRendererProvider.Context context) {} }",
        "com.mojang.blaze3d.vertex.PoseStack" to "public class PoseStack {}",
        "net.minecraftforge.client.event.RenderGuiEvent" to """
            public class RenderGuiEvent {
                public static class Post {
                    public float getPartialTick() { return 0; }
                    public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
                }
            }
        """,
        "net.minecraftforge.event.entity.player.ItemTooltipEvent" to """
            public class ItemTooltipEvent { public java.util.List<Object> getToolTip() { return null; } }
        """,
        "net.minecraft.network.chat.Component" to "public class Component { public static Component literal(String text) { return null; } }",
        "net.minecraftforge.network.simple.SimpleChannel" to "public class SimpleChannel {}",
        "net.minecraftforge.common.capabilities.Capability" to "public class Capability<T> {}",
        "net.minecraftforge.event.level.LevelEvent" to "public class LevelEvent {}"
    )

    private fun command(name: String) = """
        public class $name {
            public static com.mojang.brigadier.builder.LiteralArgumentBuilder literal(String value) { return null; }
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
        dispatcher,
        "net.minecraft.unreviewed.SharedName" to "public class SharedName {}",
        "com.mojang.brigadier.builder.LiteralArgumentBuilder" to """
            public class LiteralArgumentBuilder {
                public LiteralArgumentBuilder executes(java.util.function.ToIntFunction<Object> run) { return this; }
            }
        """,
        "javax.unbound.Transitive" to "public class Transitive {}",
        "unbound.external.Transitive" to "public class Transitive {}",
        "net.fabricmc.api.ModInitializer" to "public interface ModInitializer { void onInitialize(); }",
        "net.fabricmc.api.ClientModInitializer" to "public interface ClientModInitializer { void onInitializeClient(); }",
        "net.minecraft.item.Item" to "public class Item { public static int unreviewed() { return 1; } public Item(Settings settings) {} public static class Settings {} }",
        "net.minecraft.block.Block" to "public class Block { public Block(AbstractBlock.Settings settings) {} }",
        "net.minecraft.block.Material" to "public enum Material { STONE, WOOD, GLASS, METAL }",
        "net.minecraft.block.AbstractBlock" to """
            public class AbstractBlock { public static class Settings { public static Settings of(Material material) { return null; } } }
        """,
        "net.minecraft.util.registry.Registry" to """
            public class Registry<T> {
                public static Registry<net.minecraft.item.Item> ITEM;
                public static Registry<net.minecraft.block.Block> BLOCK;
                public static <T> T register(Registry<T> r, net.minecraft.util.Identifier id, T value) { return value; }
            }
        """,
        "net.minecraft.util.Identifier" to "public class Identifier { public Identifier(String id, String path) {} }",
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents" to
            callback("ServerLifecycleEvents", "SERVER_STARTED", "void started(Object server)",
                "public static ServerLifecycleEvents SERVER_STARTING, SERVER_STOPPING, SERVER_STOPPED;"),
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" to
            callback("ServerTickEvents", "END_SERVER_TICK", "void tick(Object server)",
                "public static ServerTickEvents START_SERVER_TICK;"),
        "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" to
            callback("ClientTickEvents", "START_CLIENT_TICK", "void tick(Object client)",
                "public static ClientTickEvents END_CLIENT_TICK;"),
        "net.fabricmc.fabric.api.event.player.UseBlockCallback" to callback("UseBlockCallback", "EVENT",
            "net.minecraft.util.ActionResult use(Player player, Object world, Object hand, Object hit)",
            "public static class Player { public Object getStackInHand(Object hand) { return null; } }"),
        "net.fabricmc.fabric.api.event.player.UseItemCallback" to callback("UseItemCallback", "EVENT",
            "net.minecraft.util.TypedActionResult use(Player player, Object world, Object hand)",
            "public static class Player { public Object getStackInHand(Object hand) { return null; } }"),
        "net.minecraft.util.ActionResult" to "public enum ActionResult { PASS }",
        "net.minecraft.util.TypedActionResult" to "public class TypedActionResult { public static TypedActionResult pass(Object s) { return null; } }",
        "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback" to callback("CommandRegistrationCallback", "EVENT",
            "void register(com.mojang.brigadier.CommandDispatcher dispatcher, Object access, Object env)"),
        "net.minecraft.server.command.CommandManager" to command("CommandManager"),
        "net.minecraft.client.option.KeyBinding" to "public class KeyBinding { public KeyBinding(String a, int b, String c) {} }",
        "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper" to """
            public class KeyBindingHelper { public static void registerKeyBinding(net.minecraft.client.option.KeyBinding key) {} }
        """,
        "net.minecraft.client.util.math.MatrixStack" to "public class MatrixStack {}",
        "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback" to
            callback("HudRenderCallback", "EVENT", "void render(net.minecraft.client.util.math.MatrixStack matrices, float delta)"),
        "net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry" to """
            public class EntityRendererRegistry {
                public static void register(Object type, java.util.function.Function<net.minecraft.client.render.entity.EntityRendererFactory.Context, Object> factory) {}
            }
        """,
        "net.minecraft.entity.EntityType" to "public class EntityType { public static EntityType SNOWBALL; }",
        "net.minecraft.client.render.entity.EntityRendererFactory" to "public interface EntityRendererFactory { class Context {} }",
        "net.minecraft.client.render.entity.FlyingItemEntityRenderer" to
            "public class FlyingItemEntityRenderer { public FlyingItemEntityRenderer(net.minecraft.client.render.entity.EntityRendererFactory.Context context) {} }",
        "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" to
            callback("ItemTooltipCallback", "EVENT", "void tooltip(Object stack, Object flags, java.util.List<Object> lines)"),
        "net.minecraft.text.Text" to "public class Text { public static Text literal(String text) { return null; } }"
    )

    fun create(root: Path, context: MigrationContext, omit: String? = null, extraFabricClass: String? = null): SdkPair {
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
        val target = fabric.filterKeys { it != omit }.toMutableMap()
        if (extraFabricClass != null) {
            target[extraFabricClass] = "public class ${extraFabricClass.substringAfterLast('.')} {}"
        }
        val lock = Files.writeString(root.resolve("sdk.json"), """
            {"schema":"modporter.sdk-pair.v1","route":"${context.route.id}",
             "source":${jar("forge", forge)},"target":${jar("fabric", target)},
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

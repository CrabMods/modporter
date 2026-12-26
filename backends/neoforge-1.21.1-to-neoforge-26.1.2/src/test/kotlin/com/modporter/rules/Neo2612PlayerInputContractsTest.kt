package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612InputContracts
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612PlayerInputContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }
    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/blaze3d/platform/Window.java" to "package com.mojang.blaze3d.platform; public class Window { public long getWindow() { return 0; } }",
            "com/mojang/blaze3d/platform/InputConstants.java" to "package com.mojang.blaze3d.platform; public class InputConstants { public static boolean isKeyDown(long handle, int key) { return false; } public static Object getKey(int key, int scan) { return null; } }",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public class Direction { public Object getNormal() { return null; } }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public static final BlockPos ZERO = new BlockPos(); }",
            "com/mojang/authlib/GameProfile.java" to "package com.mojang.authlib; public class GameProfile {}",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 { public static final Vec3 ZERO = new Vec3(); public static Vec3 atBottomCenterOf(net.minecraft.core.BlockPos pos) { return null; } }",
            "net/minecraft/world/InteractionHand.java" to "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }",
            "net/minecraft/world/InteractionResult.java" to "package net.minecraft.world; public enum InteractionResult { PASS, SUCCESS }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; import net.minecraft.world.*; import net.minecraft.world.entity.player.Player; import net.minecraft.world.phys.Vec3; public class Entity { public InteractionResult interact(Player p, InteractionHand h) { return InteractionResult.PASS; } public InteractionResult interactAt(Player p, Vec3 vec, InteractionHand h) { return InteractionResult.PASS; } }",
            "net/minecraft/world/entity/player/Inventory.java" to "package net.minecraft.world.entity.player; public class Inventory { public java.util.List<Object> offhand; }",
            "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player { public Player(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, float y, com.mojang.authlib.GameProfile g) {} public boolean isSpectator() { return false; } public boolean isCreative() { return false; } public void displayClientMessage(String text, boolean overlay) {} }",
            "net/minecraft/client/player/LocalPlayer.java" to "package net.minecraft.client.player; public class LocalPlayer extends net.minecraft.world.entity.player.Player { @Override public void displayClientMessage(String text, boolean overlay) {} }",
            "net/neoforged/neoforge/event/level/BlockEvent.java" to "package net.neoforged.neoforge.event.level; public class BlockEvent { public static class BreakEvent {} }"
        ).forEach { (path, value) -> put(api, path, value) }
        return source to api
    }
    @Test fun `container callbacks follow SimpleContainer without rewriting unrelated event buses`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/Container.java", "package net.minecraft.world; public interface Container {}")
        put(api, "net/minecraft/world/ContainerListener.java",
            "package net.minecraft.world; public interface ContainerListener { void containerChanged(Container c); }")
        put(api, "net/minecraft/world/SimpleContainer.java", """
            package net.minecraft.world;
            public class SimpleContainer implements Container {
                public void addListener(ContainerListener l) {}
                public void removeListener(ContainerListener l) {}
            }
        """.trimIndent())
        val input = put(source, "src/main/java/example/Watcher.java", """
            package example;
            import net.minecraft.world.ContainerListener;
            import net.minecraft.world.SimpleContainer;
            public class Watcher implements ContainerListener {
                public void containerChanged(net.minecraft.world.Container c) {}
                void addListener(Object value) {}
                void register(SimpleContainer previous, SimpleContainer next) {
                    previous.removeListener(this);
                    next.addListener(this);
                    this.addListener(next);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = input.readText()
        assertContains(output, "LegacyContainerListener.removeListener(previous, this)")
        assertContains(output, "LegacyContainerListener.addListener(next, this)")
        assertContains(output, "this.addListener(next)")
        val root = source.resolve("src/main/java/com/modporter/generated/example/v2612")
        assertContains(root.resolve("inventory/LegacyContainerListener.java").readText(), "void containerChanged(Container container);")
        val mixin = root.resolve("mixin/LegacyContainerListenerMixin.java").readText()
        assertContains(mixin, "setChanged()V")
        assertContains(mixin, "listener.containerChanged((SimpleContainer)(Object)this);")
        assertFalse("@ID@" in mixin || "@INVENTORY@" in mixin)
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }
    @Test fun `window lookup message destination and offhand list reads preserve evaluation count`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Calls.java", """
            package example;
            import com.mojang.blaze3d.platform.*;
            import net.minecraft.core.Direction;
            import net.minecraft.world.entity.player.*;
            import net.neoforged.neoforge.event.level.BlockEvent;
            class Calls {
                Window window() { return null; }
                Inventory inventory() { return null; }
                Player player() { return null; }
                net.minecraft.client.player.LocalPlayer local() { return null; }
                String message() { return "value"; }
                void run(Direction face) {
                    InputConstants.isKeyDown(window().getWindow(), 2);
                    InputConstants.getKey(2, -1);
                    face.getNormal();
                    player().displayClientMessage(message(), true);
                    player().displayClientMessage(message(), false);
                    local().displayClientMessage(message(), true);
                    local().displayClientMessage(message(), false);
                    new java.util.ArrayList<>(inventory().offhand);
                    new java.util.ArrayList<>().addAll(inventory().offhand);
                    BlockEvent.BreakEvent event = new BlockEvent.BreakEvent();
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("isKeyDown(window(), 2)"), output)
        assertTrue(output.contains("getKey(new net.minecraft.client.input.KeyEvent(2, -1, 0))"), output)
        assertTrue(output.contains("face.getUnitVec3i()"), output)
        assertTrue(output.contains("player().sendOverlayMessage(message())"), output)
        assertTrue(output.contains("player().sendSystemMessage(message())"), output)
        // A LocalPlayer receiver resolved to LocalPlayer's own 1.21.1 override takes the same split.
        assertTrue(output.contains("local().sendOverlayMessage(message())") && output.contains("local().sendSystemMessage(message())"), output)
        // The offhand list becomes a live slot-backed view; its receiver is still evaluated once per access.
        assertEquals(2, Regex("""com\.modporter\.generated\.example\.v2612\.inventory\.LegacyInventoryLists\.offhand\(inventory\(\)\)""").findAll(output).count(), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/inventory/LegacyInventoryLists.java").isRegularFile())
        assertEquals(2, Regex("net.neoforged.neoforge.event.level.block.BreakBlockEvent").findAll(output).count())
    }
    @Test fun `mod registers its key category on the client and keeps the first active modifier`() {
        val project = temp.resolve("keys-input").createDirectories()
        put(project, "gradle.properties", "mod_id=example\nmod_name=Example\n")
        val parser = JavaParser()
        val unit = parser.parse("""
            package example.input;
            enum ModKeys {
                TOOL_MENU;
                static void register(RegisterKeyMappingsEvent event) {
                    for (ModKeys key : values()) {
                        new KeyMapping(key.description, key.key, Example.NAME);
                    }
                }
                static void provideLang(java.util.function.BiConsumer<String, String> consumer) {}
                boolean doesModifierAndCodeMatch(int code) {
                    return modifier.equals(KeyModifier.getActiveModifier());
                }
            }
        """.trimIndent()).result.orElseThrow()
        LexicalPreservingPrinter.setup(unit)
        Neo2612InputContracts.planKeyCategories(project, unit).forEach { it() }
        val output = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        val register = output.indexOf("event.registerCategory(category);")
        assertTrue(register >= 0 && register < output.indexOf("new KeyMapping(key.description, key.key, category)"), output)
        assertContains(output, """new net.minecraft.client.KeyMapping.Category(net.minecraft.resources.Identifier.fromNamespaceAndPath("example", "controls"))""")
        assertContains(output, "KeyModifier.getActiveModifiers().stream().findFirst().orElse(KeyModifier.NONE)")
        assertContains(output, """consumer.accept("key.category.example.controls", Example.NAME);""")
        val language = Neo2612InputContracts.categoryLanguage(project, """{"example.keyinfo.toolmenu":"Focus Tool Overlay"}""")
        assertContains(language, """"key.category.example.controls": "Example"""")
        assertEquals(language, Neo2612InputContracts.categoryLanguage(project, language))
    }

    @Test fun `a player message in a record vararg stream still binds to the player member`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Status.java", """
            package example;
            import java.util.Arrays;
            import net.minecraft.world.entity.player.Player;
            record Status(String... messages) {
                void displayTo(Player player) {
                    Arrays.stream(messages).forEach(messages -> player.displayClientMessage(messages, false));
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(file.readText(), "Arrays.stream(messages).forEach(messages -> player.sendSystemMessage(messages));")
    }

    @Test fun `an armor package qualifier is not an inventory field`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/armor/Backtank.java", """
            package example.armor;
            public class Backtank { public static String state() { return "value"; } }
        """.trimIndent())
        val file = put(source, "src/main/java/example/ArmorCaller.java", """
            package example;
            class ArmorCaller { String state() { return example.armor.Backtank.state(); } }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    @Test fun `a window handle held in a local keeps one window evaluation for every key query`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Keys.java", """
            package example;
            import com.mojang.blaze3d.platform.*;
            class Keys {
                static int lookups;
                Window window() { lookups++; return null; }
                boolean both() {
                    long window = window().getWindow();
                    boolean a = InputConstants.isKeyDown(window, 1);
                    boolean b = InputConstants.isKeyDown(window, 2);
                    return a && b && window != 0;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("com.mojang.blaze3d.platform.Window modporterWindow = window();"), output)
        assertTrue(output.contains("long window = modporterWindow.handle();"), output)
        assertTrue(output.contains("InputConstants.isKeyDown(modporterWindow, 1)"), output)
        assertTrue(output.contains("InputConstants.isKeyDown(modporterWindow, 2)"), output)
        val reassigned = put(source, "src/main/java/example/Keys.java", file.readText().let { "" } + """
            package example;
            import com.mojang.blaze3d.platform.*;
            class Keys {
                Window window() { return null; }
                boolean both() { long window = window().getWindow(); window++; return InputConstants.isKeyDown(window, 1); }
            }
        """.trimIndent())
        val before = reassigned.readText()
        val refused = pass(source, api)
        assertTrue(refused.errors.any { "source-bound window object" in it }, refused.errors.joinToString())
        assertEquals(before, reassigned.readText())
    }

    @Test fun `an escaping offhand list stays a live view`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Escape.java", """
            package example;
            import net.minecraft.world.entity.player.Inventory;
            class Escape { Object view(Inventory inventory) { return inventory.offhand; } }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("return com.modporter.generated.example.v2612.inventory.LegacyInventoryLists.offhand(inventory);"), file.readText())
    }
    @Test fun `offhand list identity fails closed and aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Identity.java", """
            package example;
            import net.minecraft.world.entity.player.Inventory;
            class Identity { boolean same(Inventory inventory, Object other) { return inventory.offhand == other; } }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "list identity has no 26.1.2 counterpart" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    @Test fun `anonymous Player uses 2-arg constructor and Entity interact and interactAt combine cleanly`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/InteractEntity.java", """
            package example;
            import com.mojang.authlib.GameProfile;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.phys.Vec3;
            class InteractEntity extends Entity {
                Player make(Level level, BlockPos pos, float yaw, GameProfile profile) {
                    return new Player(level, pos, yaw, profile) {
                        @Override public boolean isSpectator() { return false; }
                        @Override public boolean isCreative() { return true; }
                    };
                }
                @Override public InteractionResult interact(Player player, InteractionHand hand) {
                    return super.interact(player, hand);
                }
                @Override public InteractionResult interactAt(Player player, Vec3 vec, InteractionHand hand) {
                    return super.interactAt(player, vec, hand);
                }
                void callOther(InteractEntity other, Player player, InteractionHand hand) {
                    other.interact(player, hand);
                    other.interactAt(player, Vec3.ZERO, hand);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("new Player(level, profile)"), output)
        assertTrue(output.contains("this.setPos(net.minecraft.world.phys.Vec3.atBottomCenterOf(pos));"), output)
        assertTrue(output.contains("public net.minecraft.world.level.GameType gameMode()"), output)
        assertTrue(output.contains("public net.minecraft.world.InteractionResult interact(net.minecraft.world.entity.player.Player modporterPlayer, net.minecraft.world.InteractionHand modporterHand, net.minecraft.world.phys.Vec3 modporterLocation)"), output)
        assertTrue(output.contains("this.modporter\$interactAt(modporterPlayer, modporterLocation, modporterHand)"), output)
        assertTrue(output.contains("this.modporter\$interact(modporterPlayer, modporterHand, modporterLocation)"), output)
        assertTrue(output.contains("other.interact(player, hand, net.minecraft.world.phys.Vec3.ZERO);"), output)
        assertTrue(output.contains("other.interact(player, hand, Vec3.ZERO);"), output)
    }

    @Test fun `early static Minecraft and Options caches inline live lookups while preserving shadowed locals and mutable fields`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/client/player/Input.java", "package net.minecraft.client.player; public class Input { public boolean jumping; public boolean left; }")
        put(api, "net/minecraft/client/player/LocalPlayer.java", "package net.minecraft.client.player; public class LocalPlayer extends net.minecraft.world.entity.player.Player { public Input input; @Override public void displayClientMessage(String text, boolean overlay) {} }")
        put(api, "net/minecraft/client/KeyMapping.java", "package net.minecraft.client; public class KeyMapping {}")
        put(api, "net/minecraft/client/Options.java", "package net.minecraft.client; public class Options { public KeyMapping keyShift; public KeyMapping keySprint; }")
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft {
                public Options options;
                public net.minecraft.client.player.LocalPlayer player;
                public static Minecraft getInstance() { return null; }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/ClientKeyBindings.java", """
            package example;
            import net.minecraft.client.KeyMapping;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Options;
            public class ClientKeyBindings {
                private static final Minecraft mc = Minecraft.getInstance();
                private static final Options settings = mc.options;
                private static final KeyMapping sneak = settings.keyShift;
                private static Options mutableSettings = Minecraft.getInstance().options;
                public static final Options PUBLIC_OPTIONS = Minecraft.getInstance().options;
                public static KeyMapping getSneak() { return settings.keyShift; }
                public static KeyMapping getDirectSneak() { return sneak; }
                public static boolean hasPlayer() { return mc.player != null; }
                public static boolean isJumping() { return mc.player != null && mc.player.input != null && mc.player.input.jumping; }
                public static KeyMapping shadowed(Options settings) { return settings.keySprint; }
                public static void rebind(Options next) { mutableSettings = next; }
                public static Options readMutable() { return mutableSettings; }
                public static KeyMapping readPublic() { return PUBLIC_OPTIONS.keySprint; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = file.readText()
        assertFalse(out.contains("private static final Minecraft mc ="), out)
        assertFalse(out.contains("private static final Options settings ="), out)
        assertFalse(out.contains("private static final KeyMapping sneak ="), out)
        assertTrue(out.contains("return net.minecraft.client.Minecraft.getInstance().options.keyShift;"), out)
        assertTrue(out.contains("return net.minecraft.client.Minecraft.getInstance().player != null;"), out)
        assertTrue(out.contains("net.minecraft.client.Minecraft.getInstance().player.input.keyPresses.jump()"), out)
        assertFalse(out.contains("mc.player"), out)
        assertTrue(out.contains("public static KeyMapping shadowed(Options settings) { return settings.keySprint; }"), out)
        assertTrue(out.contains("private static Options mutableSettings = Minecraft.getInstance().options;"), out)
        assertTrue(out.contains("public static final Options PUBLIC_OPTIONS = (net.minecraft.client.Minecraft.getInstance() != null ? net.minecraft.client.Minecraft.getInstance().options : null);"), out)
        assertTrue(out.contains("public static KeyMapping readPublic() { return net.minecraft.client.Minecraft.getInstance().options.keySprint; }"), out)
    }

    @Test fun `early instance Minecraft and Options caches inline live lookups with strict shadowing and constructor guards`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/client/player/Input.java", "package net.minecraft.client.player; public class Input { public boolean jumping; }")
        put(api, "net/minecraft/client/player/LocalPlayer.java", "package net.minecraft.client.player; public class LocalPlayer extends net.minecraft.world.entity.player.Player { public Input input; @Override public void displayClientMessage(String text, boolean overlay) {} }")
        put(api, "net/minecraft/client/KeyMapping.java", "package net.minecraft.client; public class KeyMapping {}")
        put(api, "net/minecraft/client/Options.java", "package net.minecraft.client; public class Options { public KeyMapping keyShift; public KeyMapping keySprint; public boolean hideGui; }")
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft {
                public Options options;
                public Object screen;
                public net.minecraft.client.player.LocalPlayer player;
                public static Minecraft getInstance() { return null; }
            }
        """.trimIndent())

        val ctorCached = put(source, "src/main/java/example/CtorClientHandler.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class CtorClientHandler {
                private Minecraft mc;
                public CtorClientHandler() {
                    mc = Minecraft.getInstance();
                }
                public boolean hasScreen() { return mc.screen != null; }
                public boolean isJumping() { return this.mc.player != null && this.mc.player.input.jumping; }
                public boolean render() {
                    Minecraft mc = Minecraft.getInstance();
                    return mc.options.hideGui;
                }
            }
        """.trimIndent())

        val inlineCached = put(source, "src/main/java/example/InlineInstanceClient.java", """
            package example;
            import net.minecraft.client.KeyMapping;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Options;
            public class InlineInstanceClient {
                private final Minecraft mc = Minecraft.getInstance();
                private final Options opts = mc.options;
                private final KeyMapping sneak = opts.keyShift;
                public KeyMapping getSneak() { return sneak; }
                public Options getOpts() { return opts; }
                public Object getScreen() { return mc.screen; }
            }
        """.trimIndent())

        val chainedCtor = put(source, "src/main/java/example/ChainedCtorClient.java", """
            package example;
            import net.minecraft.client.KeyMapping;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Options;
            public class ChainedCtorClient {
                private Minecraft mc;
                private Options opts;
                private KeyMapping sneak;
                public ChainedCtorClient() {
                    super();
                    mc = Minecraft.getInstance();
                    opts = this.mc.options;
                    sneak = opts.keyShift;
                }
                public ChainedCtorClient(int unused) {
                    this();
                }
                public KeyMapping getSneak() { return sneak; }
                public boolean hidden() { return opts.hideGui; }
            }
        """.trimIndent())

        val publicCtor = put(source, "src/main/java/example/PublicCtorOptions.java", """
            package example;
            import net.minecraft.client.KeyMapping;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Options;
            public class PublicCtorOptions {
                public final Options publicOptions;
                public PublicCtorOptions() {
                    this.publicOptions = Minecraft.getInstance().options;
                }
                public KeyMapping ownKey() { return this.publicOptions.keySprint; }
                public KeyMapping otherKey(PublicCtorOptions other) { return other.publicOptions.keySprint; }
            }
        """.trimIndent())

        val multiCtor = put(source, "src/main/java/example/MultiCtorClient.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class MultiCtorClient {
                private Minecraft mc;
                public MultiCtorClient() {
                    this.mc = Minecraft.getInstance();
                }
                public MultiCtorClient(int mode) {
                    this.mc = Minecraft.getInstance();
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val ctorOut = ctorCached.readText()
        assertFalse(ctorOut.contains("private Minecraft mc;"), ctorOut)
        assertFalse(Regex("""(?m)^\s*mc = Minecraft\.getInstance\(\);""").containsMatchIn(ctorOut), ctorOut)
        assertTrue(ctorOut.contains("return net.minecraft.client.Minecraft.getInstance().screen != null;"), ctorOut)
        assertTrue(ctorOut.contains("net.minecraft.client.Minecraft.getInstance().player.input.keyPresses.jump()"), ctorOut)
        assertTrue(ctorOut.contains("Minecraft mc = Minecraft.getInstance();"), ctorOut)
        assertTrue(ctorOut.contains("return mc.options.hideGui;"), ctorOut)

        val inlineOut = inlineCached.readText()
        assertFalse(inlineOut.contains("private final Minecraft mc ="), inlineOut)
        assertFalse(inlineOut.contains("private final Options opts ="), inlineOut)
        assertFalse(inlineOut.contains("private final KeyMapping sneak ="), inlineOut)
        assertTrue(inlineOut.contains("return net.minecraft.client.Minecraft.getInstance().options.keyShift;"), inlineOut)
        assertTrue(inlineOut.contains("return net.minecraft.client.Minecraft.getInstance().options;"), inlineOut)
        assertTrue(inlineOut.contains("return net.minecraft.client.Minecraft.getInstance().screen;"), inlineOut)

        val chainedOut = chainedCtor.readText()
        assertFalse(chainedOut.contains("private Minecraft mc;"), chainedOut)
        assertFalse(chainedOut.contains("private Options opts;"), chainedOut)
        assertFalse(chainedOut.contains("private KeyMapping sneak;"), chainedOut)
        assertFalse(chainedOut.contains("mc = Minecraft.getInstance();"), chainedOut)
        assertFalse(chainedOut.contains("opts = this.mc.options;"), chainedOut)
        assertFalse(chainedOut.contains("sneak = opts.keyShift;"), chainedOut)
        assertTrue(chainedOut.contains("return net.minecraft.client.Minecraft.getInstance().options.keyShift;"), chainedOut)
        assertTrue(chainedOut.contains("return net.minecraft.client.Minecraft.getInstance().options.hideGui;"), chainedOut)

        val publicOut = publicCtor.readText()
        assertTrue(publicOut.contains("public final Options publicOptions;"), publicOut)
        assertTrue(publicOut.contains("this.publicOptions = (net.minecraft.client.Minecraft.getInstance() != null ? net.minecraft.client.Minecraft.getInstance().options : null);"), publicOut)
        assertTrue(publicOut.contains("return net.minecraft.client.Minecraft.getInstance().options.keySprint;"), publicOut)
        assertTrue(publicOut.contains("return other.publicOptions.keySprint;"), publicOut)

        val multiOut = multiCtor.readText()
        assertFalse(multiOut.contains("private Minecraft mc;"), multiOut)
        assertFalse(multiOut.contains("this.mc = Minecraft.getInstance();"), multiOut)
        assertTrue(multiOut.contains("return net.minecraft.client.Minecraft.getInstance().screen;"), multiOut)

        // Idempotency
        val second = pass(source, api)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(0, second.changes.size, "Second pass should be a no-op: ${second.changes}")
    }

    @Test fun `unsafe instance Minecraft caches are left untouched`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/client/Options.java", "package net.minecraft.client; public class Options { public boolean hideGui; }")
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft {
                public Options options;
                public Object screen;
                public static Minecraft getInstance() { return null; }
            }
        """.trimIndent())

        val paramShadow = put(source, "src/main/java/example/ParamShadow.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class ParamShadow {
                private Minecraft mc;
                public ParamShadow(Minecraft mc) {
                    mc = Minecraft.getInstance();
                    this.mc = mc;
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val paramAssign = put(source, "src/main/java/example/ParamAssign.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class ParamAssign {
                private Minecraft mc;
                public ParamAssign(Minecraft mc) {
                    this.mc = mc;
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val conditional = put(source, "src/main/java/example/ConditionalInit.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class ConditionalInit {
                private Minecraft mc;
                public ConditionalInit(boolean flag) {
                    if (flag) {
                        mc = Minecraft.getInstance();
                    }
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val earlyReturn = put(source, "src/main/java/example/EarlyReturnInit.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class EarlyReturnInit {
                private Minecraft mc;
                public EarlyReturnInit(boolean flag) {
                    if (flag) return;
                    mc = Minecraft.getInstance();
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val readBeforeAssign = put(source, "src/main/java/example/ReadBeforeAssign.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Options;
            public class ReadBeforeAssign {
                private Minecraft mc;
                private Options opts;
                public ReadBeforeAssign() {
                    opts = mc.options;
                    mc = Minecraft.getInstance();
                }
                public Options getOpts() { return opts; }
            }
        """.trimIndent())

        val inlineFromCtor = put(source, "src/main/java/example/InlineFromCtor.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Options;
            public class InlineFromCtor {
                private Minecraft mc;
                private Options opts = mc.options;
                public InlineFromCtor() {
                    mc = Minecraft.getInstance();
                }
                public Options getOpts() { return opts; }
            }
        """.trimIndent())

        val reassignedInMethod = put(source, "src/main/java/example/ReassignedInMethod.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class ReassignedInMethod {
                private Minecraft mc;
                public ReassignedInMethod() {
                    mc = Minecraft.getInstance();
                }
                public void clear() { mc = null; }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val reassignedInDelegatingCtor = put(source, "src/main/java/example/ReassignedInDelegating.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class ReassignedInDelegating {
                private Minecraft mc;
                public ReassignedInDelegating() {
                    mc = Minecraft.getInstance();
                }
                public ReassignedInDelegating(boolean reset) {
                    this();
                    if (reset) mc = null;
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val missingInSecondCtor = put(source, "src/main/java/example/MissingSecondCtor.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class MissingSecondCtor {
                private Minecraft mc;
                public MissingSecondCtor() {
                    mc = Minecraft.getInstance();
                }
                public MissingSecondCtor(int unused) {
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val otherReceiver = put(source, "src/main/java/example/OtherReceiver.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class OtherReceiver {
                private Minecraft mc;
                public OtherReceiver() {
                    mc = Minecraft.getInstance();
                }
                public boolean same(OtherReceiver other) { return this.mc == other.mc; }
            }
        """.trimIndent())

        val nonPrivateNonFinal = put(source, "src/main/java/example/NonPrivateNonFinal.java", """
            package example;
            import net.minecraft.client.Minecraft;
            public class NonPrivateNonFinal {
                public Minecraft mc;
                public NonPrivateNonFinal() {
                    mc = Minecraft.getInstance();
                }
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val mixinClass = put(source, "src/main/java/example/MixinClient.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(Minecraft.class)
            public class MixinClient {
                private Minecraft mc = Minecraft.getInstance();
                public Object screen() { return mc.screen; }
            }
        """.trimIndent())

        val snapshots = listOf(
            paramShadow, paramAssign, conditional, earlyReturn, readBeforeAssign,
            reassignedInMethod, reassignedInDelegatingCtor, missingInSecondCtor,
            otherReceiver, nonPrivateNonFinal, mixinClass
        ).associateWith { it.readText() }

        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        for ((file, before) in snapshots) {
            assertEquals(before, file.readText(), "${file.fileName} should remain untouched")
        }
        // In InlineFromCtor, opts must NOT be removed/inlined because its inline initializer cannot chain off a ctor-assigned field.
        val inlineFromCtorOut = inlineFromCtor.readText()
        assertTrue(inlineFromCtorOut.contains("private Options opts ="), inlineFromCtorOut)
    }

    @Test fun `ClientInput boolean writes use LegacyClientInput while reads use keyPresses and custom Input stays untouched`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/client/player/Input.java", "package net.minecraft.client.player; public class Input { public boolean left, right, up, down, jumping, shiftKeyDown; }")
        val inputFile = put(source, "src/main/java/example/CustomInput.java", """
            package example;
            public class CustomInput {
                public boolean shiftKeyDown;
                public void toggle() { this.shiftKeyDown = true; }
            }
        """.trimIndent())
        val handlerFile = put(source, "src/main/java/example/InputHandler.java", """
            package example;
            import net.minecraft.client.player.Input;
            public class InputHandler {
                public boolean update(Input in, boolean sneak, boolean jumpFlag, boolean mask, boolean flip) {
                    in.shiftKeyDown = sneak;
                    in.jumping |= jumpFlag;
                    in.up &= mask;
                    boolean result = (in.left ^= flip);
                    return result && in.shiftKeyDown && in.right && in.down;
                }
            }
        """.trimIndent())

        val first = pass(source, api)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString())

        val out = handlerFile.readText()
        val helperFqn = "com.modporter.generated.example.v2612.client.LegacyClientInput"
        assertContains(out, "$helperFqn.setShift(in, sneak);")
        assertContains(out, "$helperFqn.orJump(in, jumpFlag);")
        assertContains(out, "$helperFqn.andForward(in, mask);")
        assertContains(out, "boolean result = ($helperFqn.xorLeft(in, flip));")
        assertContains(out, "in.keyPresses.shift()")
        assertContains(out, "in.keyPresses.right()")
        assertContains(out, "in.keyPresses.backward()")

        val customText = inputFile.readText()
        assertContains(customText, "this.shiftKeyDown = true;")

        val helperFile = source.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyClientInput.java")
        assertTrue(helperFile.exists(), "LegacyClientInput.java should be generated")
        val helperText = helperFile.readText()
        assertTrue(helperText.startsWith("// SPDX-License-Identifier: Apache-2.0"), helperText)
        assertFalse("java.lang.reflect" in helperText, helperText)
        assertFalse("Class.forName" in helperText, helperText)

        // Idempotency with 26.1.2 Input / ClientInput stubs alongside 1.21.1 stubs
        put(api, "net/minecraft/world/entity/player/Input.java", """
            package net.minecraft.world.entity.player;
            public record Input(boolean forward, boolean backward, boolean left, boolean right, boolean jump, boolean shift, boolean sprint) {}
        """.trimIndent())
        put(api, "net/minecraft/client/player/ClientInput.java", """
            package net.minecraft.client.player;
            public class ClientInput { public net.minecraft.world.entity.player.Input keyPresses; }
        """.trimIndent())
        val second = pass(source, api)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(0, second.changes.size, "Second pass should be a no-op: ${second.changes}")
    }
}

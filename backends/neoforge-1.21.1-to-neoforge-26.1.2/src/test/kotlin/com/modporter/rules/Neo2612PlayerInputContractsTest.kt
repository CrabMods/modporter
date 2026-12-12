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
}

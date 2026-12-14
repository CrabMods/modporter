package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportClientPayloadTest {
    @TempDir lateinit var root: Path
    private val old = "net.neoforged.neoforge.client.network.ClientPacketDistributor"
    private val replacement = "net.neoforged.neoforge.network.PacketDistributor"
    private val host = """
        package example;
        import net.neoforged.neoforge.common.NeoForge;
        import net.neoforged.fml.common.Mod;
        import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
        import net.neoforged.bus.api.IEventBus;
        import example.view.Keys;
        @Mod("sample") public class Entry {
            public Entry(IEventBus bus) { bus.addListener(this::prepare); }
            private void prepare(FMLClientSetupEvent e) { NeoForge.EVENT_BUS.register(new Keys()); }
        }
    """.trimIndent()
    private val packet = """
        package example.messages;
        import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
        import net.minecraft.resources.Identifier;
        public class Sync implements CustomPacketPayload {
            static final CustomPacketPayload.Type<Sync> ID =
                new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("sample", "status"));
            public Sync(boolean b) {}
            @Override public CustomPacketPayload.Type<? extends CustomPacketPayload> type() { return ID; }
        }
    """.trimIndent()
    private val event = """
        package example.view;
        import example.messages.Sync;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.minecraft.client.Minecraft;
        import net.neoforged.neoforge.client.event.InputEvent;
        import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
        public class Keys {
            boolean state;
            @SubscribeEvent public void onItem(PlayerInteractEvent.RightClickItem event) {
                if (event.getSide().isServer()) return;
                Minecraft.getInstance().setScreen(new Menu());
            }
            @SubscribeEvent public void typeKey(InputEvent.Key key) {
                if (!state) {
                    Sync msg = new Sync(state);
                    /* one */ $old.sendToServer(msg);
                }
            }
            @SubscribeEvent public void wheel(InputEvent.MouseScrollingEvent event) {
                $old.sendToServer(new Sync(!state));
                event.setCanceled(true);
            }
            @SubscribeEvent public void empty(PlayerInteractEvent.LeftClickEmpty mouse) {
                $old.sendToServer(new Sync(state = true));
            }
        }
    """.trimIndent()
    private val view = """
        package example.view;
        import example.messages.Sync;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.network.chat.Component;
        public class Menu extends Screen {
            public Menu() { super(Component.literal("start")); }
            @Override protected void init() { options(); }
            private void options() {
                Button b = Button.builder(Component.literal("ok"), btn -> choose(btn, true)).build();
                addRenderableWidget(b);
            }
            private void choose(Button button, boolean next) {
                button.active = true;
                $old.sendToServer(new Sync(next));
                button.active = false;
            }
        }
    """.trimIndent()

    private fun put(rel: String, text: String): Path {
        val path = root.resolve("src/main/java/example/$rel.java")
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        return path
    }

    private fun stage(keys: String = event, menu: String = view, mod: String = host, payload: String = packet) =
        listOf(put("view/Keys", keys), put("view/Menu", menu), put("Entry", mod), put("messages/Sync", payload))

    @Test fun nativeEventsAndPrivateButton() {
        for (eol in listOf("\n", "\r\n")) {
            val files = stage(event.replace("/* one */", "\t/* one */").replace("\n", eol), view.replace("\n", eol))
            val originals = files.associateWith { Files.readString(it) }
            val plan = BackportIdentifierPass().analyze(root)
            assertTrue(plan.errors.isEmpty(), plan.errors.toString())
            assertEquals(2, plan.notes.count { it.section == "backport-client-payload" &&
                it.text.contains("do not register or drop packets") })
            for (p in files.take(2)) {
                val original = originals.getValue(p)
                assertEquals(original, Files.readString(p))
                assertEquals(original.replace(old, replacement), plan.changes.single { it.file == p }.after)
            }
            val applied = BackportIdentifierPass().apply(root)
            assertEquals(plan.notes, applied.notes)
            for (p in files.take(2)) assertEquals(originals.getValue(p).replace(old, replacement), Files.readString(p))
            val again = BackportIdentifierPass().analyze(root)
            assertTrue(again.errors.isEmpty() && again.changes.isEmpty() && again.notes.isEmpty())
        }
    }

    private fun deny(keys: String = event, menu: String = view, mod: String = host, payload: String = packet) {
        val files = stage(keys, menu, mod, payload)
        val originals = files.associateWith { Files.readString(it) }
        val result = BackportIdentifierPass().apply(root)
        assertTrue(result.errors.isNotEmpty(), "unexpected ownership: "+result.changes.map { it.file })
        for (p in files) assertEquals(originals.getValue(p), Files.readString(p))
    }

    @Test fun uncertainObjectsAndEvaluationOrder() {
        for (value in listOf("null", "msg, msg", "msg, null", "new Sync(true) {}", "make()", "this.msg",
            "new example.messages.Sync(true)", "new Sync[]{msg}", "flag ? msg : null"))
            deny(keys=event.replace("sendToServer(msg)", "sendToServer($value)"))
        deny(keys=event.replace("/* one */", "msg = null;"))
        deny(keys=event.replace("/* one */", "if (state)"))
        deny(keys=event.replace("Sync msg", "Object msg"))
        deny(keys=event.replace("/* one */", "Runnable r = () ->"))
    }

    @Test fun registryMayReadTypeMoreThanOnce() {
        for ((before, after) in listOf("return ID;" to "return choose();", "return ID;" to "audit(); return ID;",
            "return ID;" to "return this.ID;", "static final" to "static", "static final" to "final",
            "public CustomPacketPayload" to "public synchronized CustomPacketPayload",
            "new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath(\"sample\", \"status\"))" to "build()",
            "net.minecraft.resources.Identifier" to "other.Identifier", "net.minecraft.network" to "foreign.network",
            "implements CustomPacketPayload" to "implements CustomPacketPayload, Other",
            "\"sample\"" to "\"neoforge\"", "\"sample\"" to "\"\"", "\"sample\"" to "\"c\"",
            "class Sync" to "class Sync<T>", "class Sync" to "class Sync extends Base")) deny(payload=packet.replace(before, after))
    }

    @Test fun callbackSideAndAliases() {
        for ((a,b) in listOf("InputEvent.Key" to "PlayerInteractEvent.RightClickItem",
            "void typeKey" to "static void typeKey", "public void typeKey" to "private void typeKey",
            "@SubscribeEvent public void typeKey" to "public void typeKey",
            "client.event.InputEvent" to "foreign.InputEvent", "class Keys" to "class Keys extends Base",
            "boolean state;" to "boolean state; void elsewhere() { wheel(null); }",
            "boolean state;" to "boolean state; Object net;", "boolean state;" to "boolean state; class Sync {}",
            "boolean state;" to "boolean state; Object other = this::wheel;",
            "boolean state;" to "boolean state; Class<?> c = $old.class;"))
            deny(keys=event.replace(a,b))
        for ((a,b) in listOf("FMLClientSetupEvent" to "FMLCommonSetupEvent",
            "NeoForge.EVENT_BUS.register" to "bus.register", "private void prepare" to "public void prepare",
            "bus.addListener" to "other.addListener", "@Mod(\"sample\") " to "",
            "this::prepare" to "this::somethingElse", "new Keys()" to "new Keys() {}"))
            deny(mod=host.replace(a,b))
    }

    @Test fun screenMustHaveClientOwner() {
        for ((a,b) in listOf("isServer()" to "isClient()", "if (event.getSide().isServer()) return;" to "",
            "Minecraft.getInstance()" to "factory", "setScreen(new Menu())" to "post(new Menu())",
            "net.minecraft.client.Minecraft" to "other.Minecraft", "class Keys" to "class Keys<T>",
            "public class Keys" to "@EventBusSubscriber public class Keys", "boolean state;" to "Object spare = new Menu();",
            "boolean state;" to "void f(Menu menu) { menu.init(); }", "net.minecraft.client.Minecraft;" to
                "net.minecraft.client.Minecraft; import other.Menu;", "public void onItem" to "private void onItem"))
            deny(keys=event.replace(a,b))
        deny(menu=view.replace("protected void init() { options();", "protected void init() { init(); options();"))
        deny(keys=event.replace("if (event.getSide().isServer()) return;", "if (event.getSide().isServer()) return; "+old+".sendToServer(new Sync(true));"))
    }

    @Test fun unknownButtonOwnership() {
        for ((a,b) in listOf("extends Screen" to "extends Base", "Button.builder" to "Factory.builder",
            "btn -> choose(btn, true)" to "btn -> choose(other, true)", "private void choose" to "public void choose",
            "options();" to "options(); choose(null, false);", "protected void init" to "protected void setup",
            "net.minecraft.client.gui.components.Button" to "other.Button"))
            deny(menu=view.replace(a,b))
    }

    @Test fun projectWideLifecycleAndButtonEscapes() {
        for (member in listOf("void call(Menu m) { m.init(); }", "Runnable call(Menu m) { return m::init; }",
            "java.util.function.Consumer<Menu> call() { return Menu::init; }",
            "void call(net.minecraft.client.gui.screens.Screen m) { m.init(null, 0, 0); }",
            "void call(Menu m) { m.rebuildWidgets(); }", "void call(Menu m) { m.repositionElements(); }",
            "void call(Menu m) { m.resize(null, 0, 0); }",
            "void call(net.minecraft.client.gui.components.Button b) { b.onPress(); }",
            "void call(net.minecraft.client.gui.components.Button b) { b.onClick(0,0); }",
            "void call(Menu m) { m.mouseClicked(0,0,0); }", "void call(Menu m) { m.keyPressed(null); }",
            "Runnable call(Menu m) { return m::rebuildWidgets; }")) {
            put("view/Peer", "package example.view; class Peer { $member }")
            deny()
        }
        put("view/Peer", "package example.view; public class Peer { void go() { Cache.init(); } }")
        put("view/Cache", "package example.view; public class Cache { public static void init() {} }")
        assertTrue(BackportIdentifierPass().analyze(root).errors.isEmpty())
        put("view/Peer", "package example.view; public class Peer { void go(Menu Cache) { Cache.init(); } }")
        deny()
        put("view/Peer", "package example.view; public class Peer { }")
        for (code in listOf("publish(b); addRenderableWidget(b);", "b.onPress(); addRenderableWidget(b);",
            "addWidget(b);", "addRenderableWidget(other);", "addRenderableWidget(b); publish(b);"))
            deny(menu=view.replace("addRenderableWidget(b);", code))
    }

    @Test fun crossSourceScopeAndLexicalBoundaries() {
        val path = put("view/Extra", "package example.view; public class Extra extends Keys {}")
        deny()
        Files.writeString(path, "package example.view; class Extra { void call(Keys k) { k.wheel(null); } }")
        deny()
        Files.writeString(path, "package example.view; class Extra { String text = \"$old.sendToServer(null)\"; }")
        assertTrue(BackportIdentifierPass().analyze(root).errors.isEmpty())
        for (member in listOf("void invoke() { Keys.class.getDeclaredMethod(\"wheel\"); }",
            "void invoke(String n) { Keys.class.getDeclaredMethod(n); }", "Object entry = new example.Entry(null);",
            "Object subscribe = Keys::new;", "Object screen = new Menu() {};")) {
            Files.writeString(path, "package example.view; class Extra { $member }")
            deny()
        }
        Files.writeString(path, "package net.neoforged.neoforge.network; public class PacketDistributor {}")
        deny()
    }
}

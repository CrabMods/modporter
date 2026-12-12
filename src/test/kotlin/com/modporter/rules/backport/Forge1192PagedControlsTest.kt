package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192PagedControlsTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192PagedControls
    private val layout = """
        package shelves;
        import java.util.List;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.client.gui.components.Tooltip;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.network.chat.Component;

        public final class Shelf extends Screen {
            private final List<String> names;
            private int page;
            private int pending = -1;
            Shelf(List<String> names) {
                super(Component.translatable("rack.t"));
                this.names = List.copyOf(names);
            }
            public static void open(List<String> names) {
                Minecraft game = Minecraft.getInstance();
                game.setScreen(new Shelf(names));
            }
            @Override protected void init() {
                clearWidgets();
                int span = Math.min(348, this.width - 36);
                int left = (this.width - span) / 2;
                for (int i = page * 3; i < Math.min(names.size(), page * 3 + 3); i++) {
                    int row = i;
                    int y = 23 + (i - page * 3) * 22;
                    Component label = Component.translatable("rack.row", names.get(i));
                    Button visit = addRenderableWidget(Button.builder(label, b -> Log.take(row)).bounds(left, y, span - 24, 20).build());
                    visit.active = row % 3 != 1;
                    boolean yes = row == pending;
                    Button action = addRenderableWidget(Button.builder(Component.translatable(yes ? "rack.ok" : "rack.ask"), b -> choose(row)).bounds(left + span - 24, y, 24, 20).build());
                    action.active = row % 4 != 2;
                    action.setTooltip(Tooltip.create(Component.translatable(yes ? "rack.confirm" : "rack.help")));
                }
                Button back = addRenderableWidget(Button.builder(Component.translatable("rack.prev"), b -> move(-1)).bounds(left, 105, 87, 20).build());
                back.active = page > 0;
                Button more = addRenderableWidget(Button.builder(Component.translatable("rack.next"), b -> move(1)).bounds(left + span - 87, 105, 87, 20).build());
                more.active = (page + 1) * 3 < names.size();
            }
            private void choose(int row) {
                if (pending == row) {
                    Log.take(-row - 1);
                    pending = -1;
                } else {
                    pending = row;
                }
                rebuildWidgets();
            }
            private void move(int delta) {
                page += delta;
                rebuildWidgets();
            }
            @Override public void render(GuiGraphics graphics, int mx, int my, float dt) {
                renderBackground(graphics);
                graphics.drawCenteredString(this.font, this.title, this.width / 2, 5, 0xABCDEF);
                if (names.isEmpty()) {
                    graphics.drawCenteredString(this.font, Component.translatable("rack.empty"), this.width / 2, this.height / 2 - 8, 0x5599AA);
                }
                super.render(graphics, mx, my, dt);
            }
        }
    """.trimIndent()

    private val observer = """
        package inspect;
        import shelves.Shelf;
        import java.util.List;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.client.gui.components.events.GuiEventListener;

        public final class Review {
            public static void audit(Minecraft game) {
                Shelf.open(List.of("a", "b"));
                Button first = find(game.screen, "rack.ask");
                check(first.active && first.getTooltip() != null);
                first.onPress();
                Button second = find(game.screen, "rack.ok");
                check(second.getTooltip() != null);
            }
            private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
            private static String translated(String key) { return key; }
            private static Button find(Screen page, String key) {
                String label = translated(key);
                return exact(page, label);
            }
            private static Button exact(Screen page, String label) {
                List<? extends GuiEventListener> all = page.children();
                for (GuiEventListener child : all) {
                    if (child instanceof Button b && label.equals(b.getMessage().getString())) {
                        return b;
                    }
                }
                throw new IllegalStateException("Missing " + label);
            }
        }
    """.trimIndent()

    private val recording = """
        package shelves;
        public final class Log {
            public static final StringBuilder actions = new StringBuilder();
            public static void take(int number) { actions.append(number).append('/'); }
        }
    """.trimIndent()

    private fun put(path: String, text: String) = dir.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    private fun project(screen: String = layout, probe: String = observer) = listOf(
        put("src/main/java/shelves/Shelf.java", screen),
        put("src/main/java/inspect/Review.java", probe),
        put("src/main/java/shelves/Log.java", recording),
    )

    private fun reject(files: List<Path>, name: String) {
        val before = files.map { it.readText() }
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount, name)
        assertEquals("forge1192-paged-controls", dry.refusals.single().ruleId, name)
        assertEquals(dry, pass.apply(dir), name)
        assertEquals(before, files.map { it.readText() }, name)
    }

    @Test fun preserveOriginalPressLookupAndDeferredHintsAtomically() {
        val files = project(layout.replace("    ", "\t").replace("\n", "\r\n"))
        val before = files.map { it.readText() }
        assertEquals(0, Forge1192ScreenFrame.analyze(dir).refusals.size)
        val dry = pass.analyze(dir)
        assertEquals(2, dry.changeCount, dry.toString())
        assertEquals(before, files.map { it.readText() })
        assertEquals(dry, pass.apply(dir))
        val result = files[0].readText()
        val order = listOf("ModPortButton action = addRenderableWidget(modporterButton(",
            "action.active = row % 4 != 2;", "action.modporterHint(new ModPortHint(").map { result.indexOf(it) }
        assertTrue(order.all { it > 0 } && order.zipWithNext().all { it.first < it.second })
        assertTrue("b -> choose(row)" in result)
        assertTrue("super.render(graphics, mx, my, dt); modporterFlush(graphics, mx, my);" in result)
        assertTrue("if (hint == null) return;" in result)
        assertTrue("if (hint != null && hint.text != null)" in result)
        assertTrue("first.active && Shelf.modporterHasHint(first)" in files[1].readText())
        assertTrue("check(Shelf.modporterHasHint(second))" in files[1].readText())
        assertEquals(before[2], files[2].readText())
        assertEquals(0, pass.apply(dir).changeCount)
    }

    @Test fun formNoReaderWhenThereIsNoLookup() {
        val screen = put("src/main/java/shelves/Shelf.java", layout)
        put("src/main/java/shelves/Log.java", recording)
        assertEquals(1, pass.apply(dir).changeCount)
        val emitted = screen.readText()
        assertTrue("modporterHasHint" !in emitted)
        assertTrue("int left = center - face.width(visual) / 2;" in emitted)
        assertTrue("face.drawInBatch(visual" in emitted)
        assertTrue("ModPortLayout.slices(x, y, width, height" in emitted)
        assertTrue("GuiGraphics" !in emitted)
    }

    @Test fun proveTheSameLocalRowBeforeAndAfterNeighbourConversion() {
        val group = project()
        val original = """
            package boards;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.network.chat.Component;
            public final class Pair extends Screen {
                public Pair(String name) { super(Component.literal(name)); }
                public static void open(String name) { Minecraft.getInstance().setScreen(new Pair(name)); }
                @Override protected void init() { row(33, true); }
                private void row(int y, boolean ready) {
                    List<Button> stage = new ArrayList<>();
                    if (ready) { stage.add(Button.builder(Component.literal("ok"), b -> onClose()).bounds(0, y, 0, 20).build()); }
                    if (stage.isEmpty()) { return; }
                    int x = 4;
                    int span = 84;
                    for (Button part : stage) {
                        part.setX(x);
                        part.setY(y);
                        part.setWidth(span);
                        addRenderableWidget(part);
                        x += span;
                    }
                }
                @Override public void render(GuiGraphics g, int mx, int my, float dt) {
                    g.drawCenteredString(this.font, this.title, this.width / 2, 8, 1);
                    super.render(g, mx, my, dt);
                }
            }
        """.trimIndent()
        val peer = put("src/main/java/boards/Pair.java", original.replace("part.setX(x);", "part.setX(x++);"))
        reject(group + listOf(peer), "mutating adjacent layout")
        peer.writeText(original)
        val dry = pass.analyze(dir)
        assertEquals(2, dry.changeCount, dry.toString())
        val rows = Forge1192MenuRows.apply(dir)
        assertEquals(1, rows.changeCount, rows.toString())
        val before = peer.readText()
        assertTrue("part.x = x;" in before)
        assertEquals(dry, pass.apply(dir))
        assertEquals(before, peer.readText())
    }

    @Test fun keepAuxiliaryReadersReadOnly() {
        val screen = put("src/main/java/shelves/Shelf.java", layout)
        val log = put("src/main/java/shelves/Log.java", recording)
        val read = put("src/aux/java/inspect/Review.java", observer)
        reject(listOf(screen, read, log), "cannot rewrite non-main observer")
    }

    @Test fun rejectUnprovedGeometryAndOwner() {
        for ((name, variant) in listOf(
            "octal-width" to layout.replace("Math.min(348,", "Math.min(030,"),
            "paren-minus" to layout.replace("int left =", "(span)--; int left ="),
            "side-effect-width" to layout.replace("span - 24, 20).build());", "span++ - 24, 20).build());"),
            "nonpositive" to layout.replace("span - 24, 20).build());", "span - 284, 20).build());"),
            "wrong-owner" to layout.replace("import net.minecraft.client.gui.components.Button;", "import authority.Button;"),
            "wrong-tooltip" to layout.replace("import net.minecraft.client.gui.components.Tooltip;", "import other.Tooltip;"),
            "dark-shadow" to layout.replace("private final List", "private Object net; private final List"),
            "observer-leak" to layout.replace("this.names =", "System.out.println(this); this.names ="),
        )) reject(project(screen = variant), name)
    }

    @Test fun rejectHintReorderingAndEscape() {
        for ((name, variant) in listOf(
            "timing" to layout.replace("action.active = row % 4 != 2;", "action.active = row % 4 != 2; Log.take(row);"),
            "escape" to layout.replace("action.active =", "System.out.println(action); action.active ="),
            "alias" to layout.replace("action.setTooltip(", "Button alias=action;alias.setTooltip("),
            "receiver-lock" to layout.replace("b -> choose(row)", "b -> choose(b.getWidth())"),
            "callback-block" to layout.replace("b -> choose(row)", "b -> {choose(row);}"),
            "action-read" to layout.replace("action.active = row", "action.active = action.active && row"),
            "nonliteral-hint" to layout.replace("\"rack.help\"", "names.get(row)"),
            "extra-active" to layout.replace("visit.active = row % 3 != 1;", "visit.active = row % 3 != 1; visit.active=true;"),
            "hint-delay" to layout.replace("int row = i;", "int row = i; setTooltipDelay(10);"),
            "builder-hold" to layout.replace("b -> choose(row)).bounds", "b -> choose(row)).tooltip(null).bounds"),
        )) reject(project(screen = variant), name)
    }

    @Test fun rejectUnprovedRenderAndCallbackDispatch() {
        for ((name, variant) in listOf(
            "parent-frame" to layout.replace("super.render(graphics, mx, my, dt);", "super.render(graphics, mx, my, dt); Log.take(mx);"),
            "caption-scope" to layout.replace("this.font, this.title", "other, this.title"),
            "reorder-label" to layout.replace("this.font, this.title", "this.font, Component.translatable(\"wrong\")"),
            "continued" to layout.replace("private void move", "public void move"),
            "out-of-band" to layout.replace("private void move", "private void act(Button extra) { extra.onPress(); } private void move"),
            "key-hook" to layout.replace("private void move", "public boolean keyPressed(int k,int s,int m) {return false;} private void move"),
            "mixin" to layout.replace("public final class Shelf", "@Mixin(Screen.class) public final class Shelf"),
        )) reject(project(screen = variant), name)
    }

    @Test fun rejectAliasedOrUnrelatedRead() {
        for ((name, variant) in listOf(
            "screen-reassign" to observer.replace("Button first =", "game.screen = null; Button first ="),
            "reverse-lookup" to observer.replace("private static String translated", "public static String translated"),
            "child-clear" to observer.replace("Button first =", "game.screen.children().clear(); Button first ="),
            "capture" to observer.replace("first.active &&", "first.active ||"),
            "guard-shadow" to observer.replace("private static void check", "public static void check"),
            "query-alias" to observer.replace("first.active && first.getTooltip()", "first.active && ((Button)first).getTooltip()"),
            "query-key" to observer.replace("find(game.screen, \"rack.ok\");", "find(game.screen, \"rack.prev\");"),
            "query-typed" to observer.replace("Button second =", "var second ="),
            "getter-escape" to observer.replace("check(second.getTooltip() != null);", "Object other=second.getTooltip();check(other != null);"),
            "getter-method" to observer.replace("check(second.getTooltip() != null);", "java.util.function.Supplier<?> value=second::getTooltip;"),
            "switched" to observer.replace("Button first =", "game.setScreen(null); Button first ="),
            "wrong-lookup" to observer.replace("return b;", "return null;"),
            "wrong-root" to observer.replace("all = page.children();", "all = Minecraft.getInstance().screen.children();"),
            "foreign-button" to observer.replace("import net.minecraft.client.gui.components.Button;", "import wrong.Button;"),
        )) reject(project(probe = variant), name)
    }

    @Test fun auxiliaryTypesMustNotOwnNativeMethods() {
        val files = project()
        for ((name, source) in mapOf(
            "shadow-type" to "package net.minecraft.client.gui.components; class Tooltip {}",
            "shadow-font" to "package net.minecraft.client.gui; class Font {}",
            "alias-class" to "package spy; class Entry { Class<?> reveal(Object x){return x.getClass();}}",
            "method-set" to "package spy;class Entry{void change(Button b){b.setTooltip(null);}}",
            "foreign-read" to "package outside;class Probe{void f(Object b){b.getTooltip();}}",
            "injected" to "package spy;@Mixin(AbstractWidget.class) class Entry{}",
            "peer-subclass" to "package shelves;class Other extends Shelf{}",
            "getter-shadow" to "package spy;class Entry { boolean modporterHasHint(Object b){return true;}}",
            "unparsed" to "class Broken {",
        )) reject(files + listOf(put("src/aux/java/extra/Peer.java", source)), name)
    }
}

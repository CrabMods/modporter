package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192SettingsPanelTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192ScreenFrame
    private val input = """
        package view;
        import app.data.Preferences;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.network.chat.CommonComponents;
        import net.minecraft.network.chat.Component;

        public final class Menu extends Screen {
            private final Screen parent;
            public Menu(Screen source) {
                super(Component.literal("Display"));
                this.parent = source;
            }
            public static void attach() {
                net.minecraftforge.fml.ModLoadingContext.get().registerExtensionPoint(
                    net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory.class,
                    () -> new net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory(Menu::new));
            }
            private static Component text(String option, boolean checked) {
                return Component.translatable("display." + option,
                    checked ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF);
            }
            @Override protected void init() {
                addRenderableWidget(Button.builder(text("lines", Preferences.LINES.get()), b -> {
                    Preferences.LINES.set(!Preferences.LINES.get());
                    /* preserve */ Preferences.STORE.save();
                    b.setMessage(text("lines", Preferences.LINES.get()));
                }).bounds(width / 2 - 119, height / 2 - 12, 239, 20).build());
                addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, ignored -> onClose())
                        .bounds(width / 2 - 100, height / 2 + 14, 200, 20).build());
            }
            @Override public void onClose() { minecraft.setScreen(parent); }
            @Override public void render(GuiGraphics context, int u, int v, float delta) {
                renderBackground(context);
                super.render(context, u, v, delta);
                context.drawCenteredString(font, title, width / 2, height / 2 - 41, 0xffffff);
                context.drawCenteredString(font, Component.translatable("display.note"), width / 2, 10, 53);
            }
        }
    """.trimIndent()
    private fun put(path: String, text: String) = dir.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(text)
    }
    private fun putMenu(text: String) = put("src/main/java/view/Menu.java", text)
    private fun putPeer(text: String) = put("src/client/java/app/Peer.java", text)

    @Test fun preserveCallbackOrderAndOnlyLowerTheGraphicsBoundary() {
        val before = input.replace("    ", "\t").replace("\n", "\r\n")
        val path = putMenu(before)
        val peer = putPeer("package app; class Peer { static void install(){ view.Menu.attach(); } }")
        val call = peer.readText()
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(before, path.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(call, peer.readText())
        val out = path.readText()
        assertTrue(before.substringAfter("Button.builder(").substringBefore(").bounds(") in out)
        assertTrue("modporterButton(text(\"lines\", Preferences.LINES.get()), b ->" in out)
        assertTrue("}, width / 2 - 119, height / 2 - 12, 239, 20)" in out)
        assertTrue("ConfigScreenFactory(Menu::new)" in out)
        assertTrue("minecraft.setScreen(parent)" in out)
        assertTrue("ModPortLayout.slices(x, y, width, v," in out)
        assertEquals(2, out.split("GuiComponent.drawCenteredString(context, font,").size - 1)
        assertFalse("GuiGraphics" in out || ".builder(" in out || '\n' in out.replace("\r\n", ""))
        assertEquals(0, pass.apply(dir).changeCount)
    }

    @Test fun keepImportedSaveExpressionAtTheOriginalPressSite() {
        for (action in listOf("ignored -> Preferences.STORE.save()", "clicked -> Preferences.OTHER.save(/* once */)")) {
            val before = input.replace("ignored -> onClose()", action)
            val path = putMenu(before)
            val dry = pass.analyze(dir)
            assertEquals(1, dry.changeCount, dry.toString())
            assertEquals(before, path.readText())
            assertEquals(dry, pass.apply(dir))
            val out = path.readText()
            assertEquals(1, out.split(action).size - 1)
            assertTrue("modporterButton(CommonComponents.GUI_DONE, $action, width / 2 - 100, height / 2 + 14, 200, 20)" in out)
            assertTrue("/* preserve */ Preferences.STORE.save();" in out)
            assertTrue(before.substringAfter("public static void attach()").substringBefore("private static Component") in out)
            assertEquals(0, pass.apply(dir).changeCount)
        }
    }

    private fun refusePress(action: String) {
        val before = input.replace("ignored -> onClose()", action)
        val path = putMenu(before)
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount, action)
        assertEquals(1, dry.refusals.size, action)
        assertEquals(dry, pass.apply(dir))
        assertEquals(before, path.readText(), action)
    }

    @Test fun rejectUnprovedSaveExpressionScopes() {
        for (action in listOf(
            "key -> Unknown.STORE.save()",
            "key -> Button.STORE.save()",
            "Preferences -> Preferences.STORE.save()",
            "key -> key.STORE.save()",
            "key -> Preferences.save()",
            "key -> Preferences.DEFAULT.STORE.save()",
            "key -> Preferences.lookup().save()",
        )) refusePress(action)
    }

    @Test fun rejectOtherPressCallsEvenWithAnImportedStore() {
        for (action in listOf(
            "key -> Preferences.STORE.save(true)",
            "key -> Preferences.STORE.<Object>save()",
            "key -> Preferences.STORE.flush()",
            "key -> Preferences.STORE.set(!Preferences.STORE.get())",
            "Preferences.STORE::save",
        )) refusePress(action)
    }

    private val context = "net.minecraftforge.fml.ModLoadingContext"
    private val suppliedMenu = input.replace("attach()", "attach($context owner)")
        .replace("$context.get().registerExtensionPoint", "owner.registerExtensionPoint")
    private val direct = "package app; class Entry { public static void bind($context value) { view.Menu.attach(value); } }"

    @Test fun preserveSuppliedRegistrationAndEveryDirectCaller() {
        val path = putMenu(suppliedMenu)
        val peer = put("src/main/java/app/Entry.java", direct)
        val second = direct.replace("Entry", "Delegate").replace("value", "ctx")
        val delegate = put("src/client/java/app/Delegate.java", second)
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(suppliedMenu, path.readText())
        assertEquals(dry, pass.apply(dir))
        val out = path.readText()
        val unchanged = suppliedMenu.substringAfter("this.parent = source;").substringBefore("private static Component")
        assertTrue(unchanged in out)
        assertFalse("$context.get()" in out)
        assertTrue("modporterButton(" in out)
        assertEquals(direct, peer.readText())
        assertEquals(second, delegate.readText())
        assertEquals(0, pass.apply(dir).changeCount)
    }

    private fun holdSupplied(path: Path) {
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount)
        assertEquals(Forge1192SettingsPanel.ID, dry.refusals.single().ruleId)
        assertEquals(dry, pass.apply(dir))
        assertEquals(suppliedMenu, path.readText())
    }

    @Test fun requireMainCallerForEachSuppliedFactory() {
        val path = putMenu(suppliedMenu)
        holdSupplied(path)
        putPeer(direct.replace("Entry", "Peer"))
        holdSupplied(path)
        val popup = suppliedMenu.replace("Menu", "Popup")
        val second = put("src/main/java/view/Popup.java", popup)
        put("src/main/java/app/Entry.java", direct)
        holdSupplied(path)
        assertEquals(popup, second.readText())
        put("src/main/java/app/Other.java", direct.replace("Entry", "Other").replace("Menu", "Popup"))
        assertEquals(2, pass.apply(dir).changeCount)
    }

    @Test fun rejectAnyUnprovedPeerEvenWithADirectMainCaller() {
        val path = putMenu(suppliedMenu)
        val good = put("src/main/java/app/Entry.java", direct)
        val other = direct.replace("Entry", "Peer")
        for (bad in listOf(
            other.replace("attach(value)", "attach(select(value))"),
            other.replace("attach(value)", "attach()"),
            other.replace("attach(value)", "attach(other)"),
            other.replace("attach(value)", "attach(value, value)"),
            other.replace("view.Menu", "value = null; view.Menu"),
            other.replace("view.Menu", "if (value != null) view.Menu"),
            other.replace(context, "another.ModLoadingContext"),
            other.replace(context, "$context..."),
            other.replace("class Peer", "class Peer extends Foreign"),
            other.replace("class Peer", "class Peer<T>"),
            other.replace("package app;", "package app; import another.view;"),
            other.replace("package app;", "package app; import another.*;"),
            other.replace("class Peer {", "class Peer { static Object view;"),
            other.replace("class Peer {", "class Peer { class net {}"),
            "package app; class Peer { Object install = view.Menu::attach; }",
            "package other; class view {}",
        )) {
            val peer = putPeer(bad)
            holdSupplied(path)
            assertEquals(bad, peer.readText())
            assertEquals(direct, good.readText())
        }
    }

    @Test fun rejectUnknownOrReacquiredContextAtTheFactory() {
        put("src/main/java/app/Entry.java", direct)
        for (bad in listOf(
            suppliedMenu.replace("$context owner", "ModLoadingContext owner"),
            suppliedMenu.replace("$context owner", "other.ModLoadingContext owner"),
            suppliedMenu.replace("$context owner", "$context... owner"),
            suppliedMenu.replace("owner.register", "$context.get().register"),
            suppliedMenu.replace("owner.register", "lookup(owner).register"),
            suppliedMenu.replace("owner.register", "other.register"),
            suppliedMenu.replace("owner.register", "before(); owner.register"),
        )) {
            val path = putMenu(bad)
            val dry = pass.analyze(dir)
            assertEquals(0, dry.changeCount)
            assertEquals(1, dry.refusals.size)
            assertEquals(dry, pass.apply(dir))
            assertEquals(bad, path.readText())
        }
    }

    private val named = """
        package app;
        import view.Menu;
        class Entry {
            private static final Entry Local = new Entry();
            private void attach($context ignored) {}
            public static void bind($context value) { Menu.attach(value); }
        }
    """.trimIndent()

    @Test fun preserveSingleImportedFactoryWithDirectCaller() {
        val path = putMenu(suppliedMenu)
        val peer = put("src/main/java/app/Entry.java", named)
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(suppliedMenu, path.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(named, peer.readText())
        assertTrue("owner.registerExtensionPoint(" in path.readText())
        assertTrue("modporterButton(" in path.readText())
        assertEquals(0, pass.apply(dir).changeCount)
    }

    @Test fun rejectShadowedImportedReceiverEvenWithAnIndependentMainCaller() {
        val path = putMenu(suppliedMenu)
        val good = put("src/main/java/app/Other.java", direct.replace("Entry", "Other"))
        for (bad in listOf(
            named.replace("Entry Local =", "Entry Menu ="),
            named.replace("class Entry", "class Entry extends Parent"),
            named.replace("value", "Menu"),
            named.replace("import view.Menu;", "import other.Menu;"),
            named.replace("import view.Menu;", "import view.*;"),
            named.replace("import view.Menu;", "import view.Menu; import static other.Widget.*;"),
            named.replace("Menu.attach(value)", "Menu.attach(select(value))"),
            named.replace("Menu.attach(value)", "view.Menu.attach(value)"),
            named.replace("Menu.attach(value)", "Local.attach(value)"),
            named.replace("Entry Local = new Entry()", "Menu Local = null"),
        )) {
            val peer = put("src/main/java/app/Entry.java", bad)
            holdSupplied(path)
            assertEquals(bad, peer.readText())
            assertEquals(direct.replace("Entry", "Other"), good.readText())
        }
    }

    @Test fun singleImportStillNeedsTypedFactoryAndMainCaller() {
        val path = putMenu(suppliedMenu)
        val secondary = named.replace("Entry", "Peer")
        val peer = putPeer(secondary)
        holdSupplied(path)
        assertEquals(secondary, peer.readText())
        val main = put("src/main/java/app/Entry.java", named.replace("Menu.attach(value)", "Menu.attach()"))
        putPeer("package app; class Peer {}")
        putMenu(input)
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount)
        assertEquals(1, dry.refusals.size)
        assertEquals(dry, pass.apply(dir))
        assertEquals(input, path.readText())
        assertEquals(named.replace("Menu.attach(value)", "Menu.attach()"), main.readText())
    }

    private val shortFactory = suppliedMenu.replace("package view;", "package view;\nimport $context;")
        .replace("$context owner", "ModLoadingContext owner")
    private val shortPeer = named.replace("import view.Menu;", "import view.Menu;\nimport $context;")
        .replace("class Entry {", "class Entry { static abstract class ShadowContext extends $context {}")
        .replace("$context value", "ModLoadingContext value")

    @Test fun proveImportedContextAtEachDeclarationIndependently() {
        for ((menu, peer) in listOf(shortFactory to shortPeer, shortFactory to direct, suppliedMenu to shortPeer)) {
            val path = putMenu(menu)
            val other = put("src/main/java/app/Entry.java", peer)
            val dry = pass.analyze(dir)
            assertEquals(1, dry.changeCount, dry.toString())
            assertEquals(menu, path.readText())
            assertEquals(dry, pass.apply(dir))
            val out = path.readText()
            val region = menu.substringAfter("this.parent = source;").substringBefore("private static Component")
            assertTrue(region in out && "modporterButton(" in out)
            assertFalse("$context.get()" in out)
            assertEquals(peer, other.readText())
            assertEquals(0, pass.apply(dir).changeCount)
        }
    }

    @Test fun anExactImportDoesNotProveTheBoundForwardingType() {
        val path = putMenu(shortFactory)
        val good = direct.replace("Entry", "Second")
        val other = put("src/main/java/app/Second.java", good)
        for (text in listOf(
            shortPeer.replace("class ShadowContext", "class ModLoadingContext"),
            shortPeer.replace("import $context;", ""),
            shortPeer.replace("import $context;", "import other.ModLoadingContext;"),
            shortPeer.replace("import $context;", "import net.minecraftforge.fml.*;"),
            shortPeer.replace("import $context;", "import $context; import other.ModLoadingContext;"),
            shortPeer.replace("Menu.attach(value)", "Menu.attach(select(value))"),
            shortPeer.replace("class Entry {", "class Entry extends Foreign {"),
        )) {
            val peer = put("src/main/java/app/Entry.java", text)
            val dry = pass.analyze(dir)
            assertEquals(0, dry.changeCount, text)
            assertEquals(Forge1192SettingsPanel.ID, dry.refusals.single().ruleId)
            assertEquals(dry, pass.apply(dir))
            assertEquals(shortFactory, path.readText())
            assertEquals(text, peer.readText())
            assertEquals(good, other.readText())
        }
    }

    @Test fun onlyUseTheContextImportForTheExactExistingArgument() {
        val peer = put("src/main/java/app/Entry.java", shortPeer)
        for (text in listOf(
            shortFactory.replace("import $context;", "import other.ModLoadingContext;"),
            shortFactory.replace("import $context;", "import net.minecraftforge.fml.*;"),
            shortFactory.replace("ModLoadingContext owner", "ModLoadingContext... owner"),
            shortFactory.replace("owner.registerExtensionPoint", "lookup(owner).registerExtensionPoint"),
            shortFactory.replace("ModLoadingContext owner", "$context owner"),
            input.replace("package view;", "package view;\nimport $context;"),
        )) {
            val path = putMenu(text)
            val dry = pass.analyze(dir)
            assertEquals(0, dry.changeCount, text)
            assertEquals(1, dry.refusals.size)
            assertEquals(dry, pass.apply(dir))
            assertEquals(text, path.readText())
            assertEquals(shortPeer, peer.readText())
        }
    }

    @Test fun checkSingleMemberStaticCallsEvenWhenTheMainCallerIsProved() {
        val good = put("src/main/java/app/Entry.java", direct)
        val hidden = """
            package app;
            import static view.Menu.attach;
            public final class Peer {
                public static final class Metrics {
                    private static int calls;
                    public static void attach($context ignored) { calls++; }
                }
                private static $context select($context source) { return source; }
                public static void secondary($context value) { attach(select(value)); }
            }
        """.trimIndent()
        val path = putMenu(suppliedMenu)
        val peer = putPeer(hidden)
        holdSupplied(path)
        assertEquals(hidden, peer.readText())
        for (other in listOf(
            hidden.replace("view.Menu.attach", "app.Peer.Metrics.attach"),
            hidden.replace("attach(select(value))", "Metrics.attach(select(value))"),
        )) {
            putMenu(suppliedMenu)
            putPeer(other)
            val dry = pass.analyze(dir)
            assertEquals(1, dry.changeCount, dry.toString())
            assertEquals(dry, pass.apply(dir))
            assertTrue("modporterButton(" in path.readText())
            assertEquals(other, peer.readText())
            assertEquals(direct, good.readText())
        }
    }

    @Test fun suppliedArgumentCannotSatisfyAnOldGetterFactory() {
        val path = putMenu(input)
        put("src/main/java/app/Entry.java", direct)
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount)
        assertEquals(Forge1192SettingsPanel.ID, dry.refusals.single().ruleId)
        assertEquals(dry, pass.apply(dir))
        assertEquals(input, path.readText())
    }

    @Test fun coveredWidthsIncludeTheCapsAndOddLastColumn() {
        for (width in listOf(40, 41, 199, 200, 201, 220, 359, 361, 519, 520)) {
            val path = putMenu(input.replace("239, 20", "$width, 20"))
            assertEquals(1, pass.apply(dir).changeCount)
            assertTrue("height / 2 - 12, $width, 20)" in path.readText())
        }
    }

    @Test fun rejectUnverifiedLifecycleGeometryAndPress() {
        for ((old, new) in listOf(
            "final class" to "class",
            "Menu::new" to "back -> new Menu(back)",
            "239, 20" to "39, 20",
            "239, 20" to "521, 20",
            "239, 20" to "200, 16",
            "239, 20" to "0200, 20",
            "width / 2 - 119" to "scroll()",
            "Button.builder" to "Button./* keep */builder",
            ").build()" to ").tooltip(t).build()",
            "Preferences.STORE.save()" to "store(b)",
            "!Preferences.LINES.get()" to "!Preferences.OTHER.get()",
            "import app.data.Preferences;" to "import app.data.*;",
            "minecraft.setScreen(parent)" to "minecraft.setScreen(null)",
            "renderBackground(context)" to "renderBackground(other)",
            "super.render(context, u, v" to "super.render(context, v, u",
            "context.drawCenteredString(font" to "context.drawCenteredString(other",
        )) {
            val text = input.replace(old, new)
            val path = putMenu(text)
            val result = pass.apply(dir)
            assertEquals(0, result.changeCount, new)
            assertEquals(1, result.refusals.size, new)
            assertEquals(text, path.readText())
        }
    }

    @Test fun inferredConsumersAndUnresolvedMixinsBlockEveryPendingScreen() {
        val first = putMenu(input)
        val other = input.replace("Menu", "Popup")
        val second = put("src/main/java/view/Popup.java", other)
        for (peer in listOf(
            "class Peer { void draw(Screen s) { s.render(canvas, 0, 1, 0F); } }",
            "class Peer { Object ref = x::renderWithTooltip; }",
            "class Peer { void install(int view) { view.Menu.attach(); } }",
            "class Peer { Object raw = new view.Popup(null); }",
            "@Mixin(Button.class) class Peer {}",
            "@Mixin(targets=\"view.Menu\") class Peer {}",
            "class Peer {",
        )) {
            val path = putPeer(peer)
            val dry = pass.analyze(dir)
            assertEquals(dry, pass.apply(dir))
            assertEquals(0, dry.changeCount)
            assertEquals(Forge1192SettingsPanel.ID, dry.refusals.single().ruleId)
            assertEquals(input, first.readText())
            assertEquals(other, second.readText())
            assertEquals(peer, path.readText())
        }
        putPeer("@Mixin(Distant.class) class Peer { String note = \"Menu.render\"; }")
        assertEquals(2, pass.apply(dir).changeCount)
    }

    @Test fun samePackageLanguageAliasesMustNotCaptureBridgeCalls() {
        val path = putMenu(input)
        for (decl in listOf("class Math {}", "class Double {}", "class Integer {}", "class String {}",
                "@interface Override {}", "@interface FunctionalInterface {}")) {
            val text = "package view; " + decl
            val peer = putPeer(text)
            val dry = pass.analyze(dir)
            assertEquals(0, dry.changeCount, text)
            assertEquals(dry, pass.apply(dir))
            assertEquals(Forge1192SettingsPanel.ID, dry.refusals.single().ruleId)
            assertEquals(input, path.readText())
            assertEquals(text, peer.readText())
        }
        putPeer("package arithmetic; class Math {}")
        assertEquals(1, pass.apply(dir).changeCount)
    }
}

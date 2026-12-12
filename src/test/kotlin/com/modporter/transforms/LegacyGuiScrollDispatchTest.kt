package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacyGuiScrollDispatch
import com.modporter.core.transforms.structural.ProjectSourceDeclarations
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyGuiScrollDispatchTest {
    @TempDir lateinit var root: Path

    private val screen = """
        package example;
        import net.minecraft.client.gui.screens.Screen;
        public class Reader extends Screen {
            Object first, second;
            public Reader(Object first, Object second) { this.first = first; this.second = second; }
            @Override
            public boolean mouseScrolled(double x, double y, double delta) {
                if (first instanceof Slider.Supplier chosen && chosen.control() != null) {
                    return chosen.control().mouseScrolled(x, y, delta);
                }
                if (second instanceof Slider.Supplier chosen && null != chosen.control()) {
                    return chosen.control().mouseScrolled(x, y, delta);
                }
                return super.mouseScrolled(x, y, delta);
            }
        }
    """.trimIndent()

    private val widget = """
        package example;
        import net.minecraft.client.gui.components.Button;
        public class Slider extends Button {
            public boolean active;
            @Override
            public boolean mouseScrolled(double pointerX, double pointerY, double vertical) {
                return active;
            }
            public interface Supplier { Slider control(); }
        }
    """.trimIndent()

    @Test
    fun exactSourceBounds() {
        fun run(input: String, control: String = widget, extra: List<String> = emptyList()) =
            LegacyGuiScrollDispatch.rewrite(input, ProjectSourceDeclarations.of(listOf(input, control) + extra))
        val out = run(screen)
        val expected = screen.replace(".control().mouseScrolled(x, y, delta)", ".control().mouseScrolled(x, y, 0.0D, delta)")
        assertEquals(listOf(9, 12), out.changedLines)
        assertEquals(expected, out.source)
        assertTrue(out.unresolvedLines.isEmpty())
        assertEquals(expected, run(expected).source)

        val renamed = screen.replace("Reader", "Panel").replace("Supplier", "Pick")
            .replace("control", "peek").replace("Slider", "Knob").replace("chosen", "entry")
        val renamedWidget = widget.replace("Supplier", "Pick").replace("control", "peek").replace("Slider", "Knob")
        assertEquals(renamed.replace(".peek().mouseScrolled(x, y, delta)", ".peek().mouseScrolled(x, y, 0.0D, delta)"),
            run(renamed, renamedWidget).source)
        val crlf = screen.replace("\n", "\r\n").replace("    ", "\t")
            .replace("return chosen", "/* mixed 世界 🦑 */ return chosen")
        assertEquals(crlf.replace(".control().mouseScrolled(x, y, delta)", ".control().mouseScrolled(x, y, 0.0D, delta)"),
            run(crlf).source)
        val inlineComment = screen.replace("mouseScrolled(x, y, delta)", "mouseScrolled(x, y /* needed */, delta)")
        assertEquals(inlineComment.replace(".control().mouseScrolled(x, y /* needed */, delta)",
            ".control().mouseScrolled(x, y, 0.0D /* needed */, delta)"), run(inlineComment).source)

        val providerDrifts = listOf(
            widget.replace("Slider control();", "Object control();"),
            widget.replace("Slider control();", "Slider control(int... index);"),
            widget.replace("Slider control();", "Slider control(); Slider control(int... index);"),
            widget.replace("Slider control();", "Slider control(); boolean mouseScrolled(double x, double y, double z);")
                .replace("Slider control();", "Bogus control();")
                + "\nclass Bogus { public boolean mouseScrolled(double x,double y,double z){ return false; } }",
            widget.replace("public interface Supplier", "public interface Supplier<T>"),
            widget.replace("public interface Supplier", "public interface Supplier extends External"),
            widget.replace("public boolean mouseScrolled(double pointerX", "private boolean mouseScrolled(double pointerX"),
            widget.replace("public interface Supplier", "public boolean mouseScrolled(double x, double y, int h, double v) { return false; } public interface Supplier"),
            widget.replace("public interface Supplier", "public boolean mouseScrolled(double x, double y, double h, double v) { return false; } public interface Supplier"),
            widget.replace("extends Button", "extends Helper").replace(
                "public class Slider", "class Helper extends Button {} public class Slider")
        )
        for (drift in providerDrifts) {
            val refusal = run(screen, drift)
            assertEquals(screen, refusal.source)
            assertEquals(listOf(9, 12), refusal.unresolvedLines)
            assertTrue(refusal.changedLines.isEmpty())
        }

        val branchDrifts = listOf(
            screen.replace("&&", "||"),
            screen.replace("&& chosen.control() != null", "").replace("&& null != chosen.control()", ""),
            screen.replace("return chosen.control().mouseScrolled(x, y, delta);", "return chosen.control().mouseScrolled(x, y, ++delta);"),
            screen.replace("return chosen.control().mouseScrolled(x, y, delta);", "return !chosen.control().mouseScrolled(x, y, delta);"),
            screen.replace("return chosen.control().mouseScrolled(x, y, delta);", "return (chosen.control().mouseScrolled(x, y, delta));"),
            screen.replace("return chosen.control().mouseScrolled(x, y, delta);", "return chosen.control().mouseScrolled(x, delta, y);")
        )
        for (drift in branchDrifts) {
            val refusal = run(drift)
            assertEquals(drift, refusal.source)
            assertEquals(listOf(9, 12), refusal.unresolvedLines)
        }
        val unrelated = screen.replace("extends Screen", "extends UnknownScreen")
        assertEquals(unrelated, run(unrelated).source)
        assertTrue(run(unrelated).unresolvedLines.isEmpty())
        val shadow = "package net.minecraft.client.gui.components; public class Button {}"
        assertEquals(screen, run(screen, extra = listOf(shadow)).source)
    }

    @Test
    fun actualSourcePipelineAndJavacDispatch() {
        fun put(base: Path, path: String, source: String): Path =
            base.resolve(path).also { it.parent.createDirectories(); it.writeText(source) }
        val s = put(root, "src/main/java/example/Reader.java", screen)
        val w = put(root, "src/main/java/example/Slider.java", widget)
        val unknown = put(root, "src/main/java/example/UnknownReader.java", screen.replace("class Reader", "class UnknownReader").replace("public Reader", "public UnknownReader")
            .replace("Slider.Supplier", "External.Provider"))
        val plan = StructuralRefactorPass().analyze(root)
        assertEquals(screen, s.readText())
        assertTrue(plan.errors.isEmpty(), plan.errors.joinToString("\n"))
        assertEquals(listOf(9, 12), plan.changes.filter { it.ruleId == LegacyGuiScrollDispatch.RULE_ID }.map { it.line })
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.20.1"), PlatformCoordinate.parse("neoforge@1.21.1")))
        val results = MigrationEngine.run(root, context, PipelineOptions(offline = true, resolveDeps = false))
        assertEquals(context, results.migrationContext)
        assertTrue(results.passResults.flatMap { it.errors }.isEmpty(), results.passResults.joinToString("\n") { it.errors.toString() })
        val pass = results.passResults.first { it.changes.any { c -> c.ruleId == LegacyGuiScrollDispatch.RULE_ID } }
        assertTrue(pass.notes.any { it.text.contains(LegacyGuiScrollDispatch.POLICY) })
        assertTrue(pass.notes.any { it.text.contains("UnknownReader.java:9") && it.text.contains(LegacyGuiScrollDispatch.RULE_ID) })
        assertContains(unknown.readText(), ".control().mouseScrolled(x, y, delta)")
        val migrated = s.readText()
        assertContains(migrated, "double scrollX, double delta")
        assertEquals(2, Regex("""\.control\(\)\.mouseScrolled\(x, y, 0\.0D, delta\)""").findAll(migrated).count())
        assertContains(migrated, "return super.mouseScrolled(x, y, 0, delta);")
        assertFalse(migrated.contains("return false;"))
        assertTrue(StructuralRefactorPass().apply(root).changes.none { it.ruleId == LegacyGuiScrollDispatch.RULE_ID })

        // Local semantic fixtures only, introduced AFTER the migration engine has collected real
        // project declarations. Never fed to the producer or shipped. This runs emitted Java,
        // not a game or the native host's pre/post hook wrappers.
        val harnessRoot = root.resolve("javac-control")
        val platformScreen = put(harnessRoot, "net/minecraft/client/gui/screens/Screen.java", """
            package net.minecraft.client.gui.screens;
            public class Screen {
                public int calls;
                public double h;
                public double v;
                public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
                    calls++; h=horizontal; v=vertical; return true;
                }
            }
        """.trimIndent())
        val platformButton = put(harnessRoot, "net/minecraft/client/gui/components/Button.java", """
            package net.minecraft.client.gui.components;
            public class Button {
                public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
                    return false;
                }
            }
        """.trimIndent())
        val scenario = put(harnessRoot, "example/Run.java", """
            package example;
            public class Run {
                static class Spy extends Slider {
                    int visits;
                    double seenH, seenV;
                    @Override public boolean mouseScrolled(double x, double y, double h, double v) {
                        visits++; seenH=h; seenV=v; return super.mouseScrolled(x,y,h,v);
                    }
                    public boolean mouseScrolled(double x,double y,int h,double v) {
                        throw new AssertionError("unrelated int overload reached");
                    }
                }
                static class Slot implements Slider.Supplier {
                    int reads; Slider guard, actual;
                    Slot(Slider guard, Slider actual) { this.guard=guard; this.actual=actual; }
                    public Slider control() { return ++reads == 1 ? guard : actual; }
                }
                static void check(boolean ok) {
                    if (!ok) throw new AssertionError("source observable order/result changed");
                }
                public static void test() {
                    Spy actual = new Spy(), guard = new Spy(), ignored = new Spy();
                    Slot left = new Slot(guard, actual), right = new Slot(ignored,ignored);
                    Reader r = new Reader(left,right);
                    check(!r.mouseScrolled(16,24,6,0)); // existing pure-X normal target invocation
                    check(left.reads==2 && right.reads==0 && r.calls==0 && actual.visits==1 && guard.visits==0);
                    check(actual.seenH==0 && actual.seenV==0);

                    Spy second = new Spy();
                    second.active=true;
                    Slot missingLeft = new Slot(null,null), actualRight = new Slot(second,second);
                    Reader yOnly = new Reader(missingLeft,actualRight);
                    check(yOnly.mouseScrolled(16,24,0,-2));
                    check(missingLeft.reads==1 && actualRight.reads==2 && second.visits==1 && yOnly.calls==0);
                    check(second.seenH==0 && second.seenV==-2);

                    Spy dual = new Spy();
                    dual.active=true;
                    Reader dualAxes = new Reader(null,new Slot(dual,dual));
                    check(dualAxes.mouseScrolled(16,24,9,3));
                    check(dual.visits==1 && dual.seenH==0 && dual.seenV==3 && dualAxes.calls==0);
                    Spy rightFalse = new Spy();
                    Reader deniedRight = new Reader(null, new Slot(rightFalse,rightFalse));
                    check(!deniedRight.mouseScrolled(16,24,9,3));
                    check(rightFalse.visits==1 && deniedRight.calls==0);

                    Reader absent = new Reader(null,null);
                    check(absent.mouseScrolled(16,24,9,-4));
                    check(absent.calls==1 && absent.h==0 && absent.v==-4);
                }
            }
        """.trimIndent())
        val classes = harnessRoot.resolve("classes").createDirectories()
        val compiler = checkNotNull(ToolProvider.getSystemJavaCompiler())
        val exit = compiler.run(null, null, null, "--release", "17", "-d", classes.toString(),
            s.toString(), w.toString(), platformScreen.toString(), platformButton.toString(), scenario.toString())
        assertEquals(0, exit)
        URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            loader.loadClass("example.Run").getMethod("test").invoke(null)
        }
    }
}

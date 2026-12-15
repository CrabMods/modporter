package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ForgeRegistrySubscriberDirectJavaTest {
    @TempDir lateinit var project: Path

    @Test fun directThisNullPreservesBodyAndNativeSelection() {
        val out = migrate("void caller() { this.observe(null); }")
        assertTrue(out.contains("if (event != null && event.getRegistryKey() !="))
        assertTrue(out.contains("this.observe(null);"))
    }

    @Test fun stockDispatchStillTestsRegistryForNonNullEvents() {
        val out = migrate("""
            private void observe(String input) {}
            static final class Foreign {
                void observe(Object input) {}
                void caller() { this.observe(null); }
            }
        """.trimIndent())
        assertTrue(out.contains("if (event != null && event.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS) return;"))
    }

    private val overloaded = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.GenericEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class Totals {
            private int visits;

            @SubscribeEvent(receiveCanceled = true)
            public void notice(RegistryEvent.Register<Item> event) {
                visits++;
            }

            private void notice(GenericEvent<?> other) {
                visits += 2;
            }

            void direct() {
                this.notice(null);
            }
        }
    """.trimIndent() + "\n"

    private fun retained(text: String) {
        val file = project.resolve("src/main/java/orchard").createDirectories().resolve("Totals.java")
        file.writeText(text)
        val pass = ForgeRegistrySubscribers()
        val result = pass.analyze(project)
        assertEquals(0, result.changeCount)
        assertEquals(0, result.errorCount)
        assertEquals("src/main/java/orchard/Totals.java: unproved overload selection for a direct null registry call; subscribers unchanged",
            result.skipped.single())
        assertEquals(text, file.readText())
        assertEquals(result, pass.apply(project))
        assertEquals(text, file.readText())
    }

    @Test fun registerWasMoreSpecificThanTheGenericEventOverload() {
        retained(overloaded)
    }

    @Test fun anUnqualifiedCallCanSelectTheSameOverload() {
        retained(overloaded.replace("this.notice(null)", "notice(null)"))
    }

    @Test fun aQualifiedEnclosingReceiverIsNotAPeer() {
        retained(overloaded.replace("void direct() {", "class Inner { void direct() {")
            .replace("this.notice(null);", "Totals.this.notice(null); }"))
    }

    @Test fun aGeneratedCallerCanDependOnTheSameOrdering() {
        val caller = project.resolve("src/generated/java/orchard").createDirectories().resolve("Calls.java")
        val text = "package orchard; class Calls { void direct(Totals counter) { counter.notice(null); } }"
        caller.writeText(text)
        retained(overloaded.replace("private void notice", "public void notice").replace("this.notice(null);", ""))
        assertEquals(text, caller.readText())
    }

    @Test fun otherArityAndPrimitiveOverloadsCannotCompeteForNull() {
        val out = migrate("""
            private void observe(int other) {}
            private void observe(Object other, int count) {}
            void caller() { this.observe(null); }
        """.trimIndent())
        assertTrue(out.contains("this.observe(null);"))
        assertTrue(out.contains("observe(net.minecraftforge.registries.RegisterEvent event)"))
    }

    @Test fun anotherDeclarationAloneIsNotAnInvocation() {
        val out = migrate("private void observe(net.minecraftforge.eventbus.api.GenericEvent<?> other) {}")
        assertTrue(out.contains("observe(net.minecraftforge.registries.RegisterEvent event)"))
        assertTrue(out.contains("observe(net.minecraftforge.eventbus.api.GenericEvent<?> other)"))
    }

    private fun migrate(extra: String): String {
        val subscriber = project.resolve("src/main/java").createDirectories().resolve("Receiver.java")
        subscriber.writeText("""
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            final class Receiver {
                private int touched;
                @SubscribeEvent(receiveCanceled = true) public void observe(RegistryEvent.Register<Item> event) { touched++; }
                $extra
            }
        """.trimIndent())
        val output = ForgeRegistrySubscribers().apply(project)
        assertEquals(1, output.changeCount)
        assertTrue(output.skipped.isEmpty())
        return subscriber.readText()
    }
}

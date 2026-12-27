package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.stmt.IfStmt
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class GuardedMenuSubscribersTest {
    @TempDir lateinit var root: Path
    private val pass = StructuralRefactorPass()
    private val guard = """ModList.get().isLoaded("addon")"""
    private val action = """event.enqueueWork(() -> { MenuScreens.register(Menus.EXTRA.get(), ExtraScreen::new); });"""
    private val owner = """
        package example;
        import net.neoforged.api.distmarker.Dist;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.fml.ModList;
        import net.neoforged.fml.common.EventBusSubscriber;
        import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
        import net.minecraft.client.gui.screens.MenuScreens;
        public class Integration {
            @EventBusSubscriber(modid = "example", value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
            public static class Screens {
                @SubscribeEvent
                public static void setup(FMLClientSetupEvent event) {
                    if ($guard) {
                        $action
                    }
                }
            }
        }
    """.trimIndent()
    private val main = """
        package example;
        import net.neoforged.bus.api.IEventBus;
        import net.neoforged.fml.common.Mod;
        @Mod("example")
        public class Example {
            public Example(IEventBus modBus) {
            }
        }
    """.trimIndent()

    private fun files(source: String, entry: String = main): Pair<Path, Path> {
        val dir = root.resolve("src/main/java/example").createDirectories()
        return dir.resolve("Integration.java").apply { writeText(source) } to
            dir.resolve("Example.java").apply { writeText(entry) }
    }

    @Test fun retainsOneNativeClientModBusRegistration() {
        val (file, entry) = files(owner)
        pass.migrateMenuScreensRegistration(root, false)
        pass.migrateStaticModBusSubscribers(root, false)
        pass.cleanupEventBusSubscriber(root, false)
        val output = file.readText()
        assertEquals(main, entry.readText())
        assertContains(output, "value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD")
        assertEquals(1, Regex("@SubscribeEvent").findAll(output).count())
        assertEquals(1, Regex("event\\.register\\(").findAll(output).count())
        assertFalse("enqueueWork" in output || "FMLClientSetupEvent" in output)
        val parsed = JavaParser().parse(output)
        assertTrue(parsed.isSuccessful, output)
        val method = parsed.result.get().findAll(MethodDeclaration::class.java).single()
        assertEquals("RegisterMenuScreensEvent", method.parameters.single().typeAsString)
        val branch = method.body.get().statements.single() as IfStmt
        assertEquals(guard, branch.condition.toString())
        assertContains(branch.thenStmt.toString(), "event.register(Menus.EXTRA.get(), ExtraScreen::new);")
    }

    @Test fun preservesBothAvailabilityPredicatesAndParameterName() {
        val both = """$guard && ModList.get().isLoaded("another")"""
        val input = owner.replace(guard, both).replace("Event event", "Event e").replace("event.enqueue", "e.enqueue")
        val result = pass.migrateLegacyMenuScreensRegistration(input)
        assertContains(result, "if ($both)")
        assertContains(result, "e.register(")
        assertFalse("event.register(" in result)
    }

    @Test fun rejectsUnprovedBranchesAndSideEffects() {
        for (unsafe in listOf(
            owner.replace("if (", "touch(); if ("),
            owner.replace(guard, "enabled()"),
            owner.replace(guard, "FMLLoader.getDist() == Dist.CLIENT"),
            owner.replace(guard, "ModList.get().isLoaded(dynamicId)"),
            owner.replace(action, "$action touch();"),
            owner.replace("MenuScreens.register", "touch(); MenuScreens.register")
        )) assertFailsWith<IllegalArgumentException> { pass.migrateLegacyMenuScreensRegistration(unsafe) }
    }

    @Test fun unrelatedGuardDoesNotChangeRegularClientRegistration() {
        val plain = owner.replace("if ($guard) {\n                $action\n            }",
            "MenuScreens.register(Menus.EXTRA.get(), ExtraScreen::new);")
            .replace("class Screens {", "class Screens {\n        static boolean available() { return $guard; }")
        val (_, entry) = files(plain)
        pass.migrateMenuScreensRegistration(root, false)
        pass.migrateStaticModBusSubscribers(root, false)
        assertContains(entry.readText(), "Integration.Screens::setup")
    }

    @Test fun refusesActiveOwnerOverloadsAndDuplicateListeners() {
        for (extra in listOf("static { touch(); }", "static Object value = create();", "public static void setup(int i) {}",
            "@SubscribeEvent public static void other(OtherEvent event) { touch(); }", "")) {
            val source = owner.replace("class Screens {", "class Screens { $extra")
            val input = if (extra.isEmpty()) main.replace("IEventBus modBus) {",
                "IEventBus modBus) { modBus.addListener(Integration.Screens::setup);") else main
            val (_, entry) = files(source, input)
            pass.migrateMenuScreensRegistration(root, false)
            assertFailsWith<IllegalArgumentException> { pass.migrateStaticModBusSubscribers(root, false) }
            assertEquals(input, entry.readText())
        }
    }
}

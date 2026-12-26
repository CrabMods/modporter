package com.modporter.transforms

import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.constructorEventBusParameterExpressionAt
import com.modporter.core.transforms.structural.removeExplicitModListenerAnnotations
import com.modporter.core.transforms.structural.migrateAbstractEventSubscriptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FmlEventBusExecutableScopeTest {
    @TempDir
    lateinit var project: Path

    @Test
    fun `abstract game subscriptions use every concrete subtype and preserve the original body`() {
        val source = """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.event.entity.player.*;
            import net.neoforged.neoforge.client.event.*;
            class Events {
                @SubscribeEvent
                public void interact(PlayerInteractEvent e) {
                    if (e instanceof PlayerInteractEvent.LeftClickBlock) clicked();
                    observe(e);
                }
                @SubscribeEvent public static void layer(RenderGuiLayerEvent e) { draw(e); }
                @SubscribeEvent public void block(PlayerInteractEvent.RightClickBlock event) {}
            }
        """.trimIndent()
        val pass = StructuralRefactorPass()
        val out = pass.migrateAbstractEventSubscriptions(source)
        assertEquals(10, Regex("@SubscribeEvent").findAll(out).count(), out)
        assertEquals(1, Regex("observe\\(e\\)").findAll(out).count(), out)
        assertTrue(out.contains("if (e instanceof PlayerInteractEvent.LeftClickBlock) clicked();"), out)
        assertTrue(out.contains("@SubscribeEvent public void block(PlayerInteractEvent.RightClickBlock event)"), out)
        assertFalse(out.contains("@SubscribeEvent public static void layer("), out)
        for (sub in listOf("RightClickBlock", "LeftClickBlock", "EntityInteract", "EntityInteractSpecific",
                "RightClickItem", "LeftClickEmpty", "RightClickEmpty")) {
            assertTrue(out.contains("public void modporter\$interact\$$sub("), out)
            assertTrue(out.contains("PlayerInteractEvent.$sub event)"), out)
        }
        for (sub in listOf("Pre", "Post")) assertTrue(out.contains("public static void modporter\$layer\$$sub("), out)
        assertEquals(out, pass.migrateAbstractEventSubscriptions(out))
    }

    @Test
    fun `abstract event migration leaves unrelated types ambiguous ownership and name collisions alone`() {
        val source = """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.event.entity.player.*;
            class Events {
                @SubscribeEvent public void handle(PlayerInteractEvent e) {}
            }
        """.trimIndent()
        val pass = StructuralRefactorPass()
        for (negative in listOf(
            source.replace("net.neoforged.bus.api.SubscribeEvent", "other.SubscribeEvent"),
            source.replace("class Events", "import other.PlayerInteractEvent;\nclass Events"),
            source.replace("class Events", "class PlayerInteractEvent {}\nclass Events"),
            source.replace("class Events {", "class Events { void modporter\$handle\$LeftClickBlock() {}"),
            source.replace("PlayerInteractEvent e", "PlayerInteractEvent.LeftClickBlock e")
        )) assertEquals(negative, pass.migrateAbstractEventSubscriptions(negative))
    }

    @Test
    fun `explicit mod listener stays on its constructor bus while game events keep their annotation`() {
        val file = project.resolve("src/main/java/example/Example.java")
        file.parent.createDirectories()
        file.writeText("""
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
            import net.neoforged.neoforge.event.entity.player.PlayerEvent;
            @Mod("example")
            public class Example {
                public static IEventBus modEventBus;
                public Example(ModContainer modContainer) {
                    modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
                    modEventBus.addListener(this::tabs);
                    NeoForge.EVENT_BUS.register(this);
                }
                @SubscribeEvent
                public void tabs(BuildCreativeModeTabContentsEvent event) {}
                @SubscribeEvent
                public void player(PlayerEvent event) {}
            }
        """.trimIndent())
        val result = StructuralRefactorPass().apply(project)
        val text = file.readText()
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(text.contains("Example.modEventBus = modEventBus;"), text)
        assertTrue(text.contains("modEventBus.addListener(this::tabs);"), text)
        assertTrue(text.contains("NeoForge.EVENT_BUS.register(this);"), text)
        assertTrue(text.contains("public void tabs("), text)
        assertFalse(text.substringBefore("public void tabs(").contains("@SubscribeEvent"), text)
        assertTrue(text.substringAfter("public void tabs(").contains("@SubscribeEvent"), text)
    }

    @Test
    fun `a shadow event type or an unproven registration is never stripped`() {
        val source = """
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
            @Mod("sample") class Sample {
                Sample(IEventBus bus) { bus.addListener(this::handle); NeoForge.EVENT_BUS.register(this); }
                @SubscribeEvent public void handle(BuildCreativeModeTabContentsEvent event) {}
            }
        """.trimIndent()
        val pass = StructuralRefactorPass()
        for (negative in listOf(
            source.replace("net.neoforged.neoforge.event.", "other."),
            source.replace("bus.addListener", "other.addListener"),
            source.replace("bus.addListener", "if (flag) bus.addListener"),
            source.replace("NeoForge.EVENT_BUS.register(this)", "another.register(this)"),
            source.replace("@SubscribeEvent", "@SubscribeEvent(priority = HIGH)")
        )) assertTrue(pass.removeExplicitModListenerAnnotations(negative) == negative, negative)
    }

    @Test
    fun `injected constructor bus does not escape into static registration helper`() {
        val file = project.resolve("src/main/java/example/Example.java")
        file.parent.createDirectories()
        file.writeText("""
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
            @Mod(Example.ID)
            public class Example {
                public static final String ID = "example";
                public Example(ModContainer modContainer) {
                    onCtor();
                    FMLJavaModLoadingContext.get().getModEventBus().register(this);
                }
                public static void onCtor() {
                    IEventBus modEventBus = FMLJavaModLoadingContext.get()
                        .getModEventBus();
                    modEventBus.register(Example.class);
                }
            }
        """.trimIndent())

        val result = StructuralRefactorPass().apply(project)
        val generated = file.readText()
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(generated.contains("modEventBus.register(this);"), generated)
        assertFalse(generated.contains("IEventBus modEventBus = modEventBus;"), generated)
        assertTrue(generated.contains(
            "IEventBus modEventBus = net.neoforged.fml.ModList.get().getModContainerById(Example.ID).orElseThrow().getEventBus();"
        ), generated)
        assertTrue(generated.contains("modEventBus.register(Example.class);"), generated)
    }

    @Test
    fun `native mod constructor bus is the only eligible static getter replacement`() {
        val source = """
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
            @Mod("example")
            public class Example {
                public Example(IEventBus modEventBus, ModContainer modContainer) {
                    IEventBus direct = FMLJavaModLoadingContext.get().getModEventBus();
                    Runnable deferred = () -> FMLJavaModLoadingContext.get().getModEventBus().register(this);
                    Object anonymous = new Object() {
                        IEventBus bus() {
                            return FMLJavaModLoadingContext.get().getModEventBus();
                        }
                    };
                }
                private static void helper(IEventBus gameBus) {
                    IEventBus helperBus = FMLJavaModLoadingContext.get().getModEventBus();
                }
            }
        """.trimIndent()
        val getter = "FMLJavaModLoadingContext.get().getModEventBus()"
        val offsets = Regex(Regex.escape(getter)).findAll(source).map { it.range.first }.toList()
        val pass = StructuralRefactorPass()

        assertTrue(offsets.size == 4, "expected four getter fixtures, got $offsets")
        assertTrue(
            pass.constructorEventBusParameterExpressionAt(source, offsets[0], "Example") == "modEventBus"
        )
        assertTrue(pass.constructorEventBusParameterExpressionAt(source, offsets[1], "Example") == null)
        assertTrue(pass.constructorEventBusParameterExpressionAt(source, offsets[2], "Example") == null)
        assertTrue(pass.constructorEventBusParameterExpressionAt(source, offsets[3], "Example") == null)
    }

    @Test
    fun `static getter does not borrow an arbitrary helper event bus`() {
        val file = project.resolve("src/main/java/example/Example.java")
        file.parent.createDirectories()
        file.writeText("""
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.common.NeoForge;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
            @Mod(Example.ID)
            public class Example {
                public static final String ID = "example";
                public Example(ModContainer modContainer) {
                    FMLJavaModLoadingContext.get().getModEventBus().register(this);
                    onCtor(NeoForge.EVENT_BUS);
                }
                private static void onCtor(IEventBus gameBus) {
                    IEventBus helperBus =
                        FMLJavaModLoadingContext.get().getModEventBus();
                    Registration.init(helperBus, gameBus);
                }
            }
        """.trimIndent())

        val result = StructuralRefactorPass().apply(project)
        val generated = file.readText()

        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(generated.contains("modEventBus.register(this);"), generated)
        assertFalse(generated.contains("IEventBus helperBus = gameBus;"), generated)
    }
}

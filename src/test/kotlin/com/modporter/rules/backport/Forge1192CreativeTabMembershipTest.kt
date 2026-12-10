package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192CreativeTabMembershipTest {
    @TempDir lateinit var project: Path
    private val source get() = project.resolve("src/main/java/demo/Collection.java")
    private val observedShape = """
        package demo;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.CreativeModeTabs;
        import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;
        @Mod.EventBusSubscriber(modid = "demo", bus = Mod.EventBusSubscriber.Bus.MOD)
        public class Collection {
            static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
            static final RegistryObject<Item> ONE = ITEMS.register("one", () -> new Ours(props()));
            static final RegistryObject<Item> TWO = ITEMS.register("two", () -> new Item(new Item.Properties().stacksTo(1)));
            static final RegistryObject<Item>[] MEMBERS = new RegistryObject[] { ONE, TWO };
            static Item.Properties props() { return new Item.Properties(); }
            @SubscribeEvent
            public static void contents(BuildCreativeModeTabContentsEvent event) {
                if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
                    for (RegistryObject<Item> item : MEMBERS) { event.accept(item); }
                }
            }
        }
        class Ours extends Item {
            Ours(Properties init) { super(init.durability(32)); }
        }
    """.trimIndent()

    private fun setup(text: String) {
        source.parent.createDirectories()
        source.writeText(text)
    }

    @Test fun `matches original native item properties and does not remove other code`() {
        setup(observedShape)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.errors.toString())
        assertEquals(3, dry.changes.size)
        assertEquals(observedShape, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val output = source.readText()
        assertTrue("new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in output, output)
        assertTrue("stacksTo(1).tab(CreativeModeTab.TAB_TOOLS)" in output, output)
        assertTrue("super(init.durability(32))" in output)
        assertTrue("BuildCreativeModeTabContentsEvent" !in output)
        assertTrue("import net.minecraft.world.item.CreativeModeTab;" in output)
        val second = Forge1192CreativeTabMembership.apply(project)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty())
    }

    @Test fun `rejects reordered membership dynamic insertion and unproved constructor forwarding`() {
        for (text in listOf(
            observedShape.replace("{ ONE, TWO }", "{ TWO, ONE }"),
            observedShape.replace("event.accept(item);", "if (true) event.accept(item);"),
            observedShape.replace("super(init.durability(32));", "super(new Item.Properties());"),
            observedShape.replace("Bus.MOD", "Bus.FORGE")
        )) {
            setup(text)
            val result = Forge1192CreativeTabMembership.apply(project)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(text, source.readText())
        }
    }
}

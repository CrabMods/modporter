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

    private fun branches(second: String) = observedShape.replace(
        "for (RegistryObject<Item> item : MEMBERS) { event.accept(item); }",
        "event.accept(ONE); } else if (event.getTabKey() == CreativeModeTabs.$second) { event.accept(TWO);"
    )

    private fun rejects(text: String) {
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isNotEmpty() && dry.changes.isEmpty(), dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        assertEquals(text, source.readText())
    }

    @Test fun `different items do not make a repeated else if key reachable`() {
        rejects(branches("TOOLS_AND_UTILITIES"))
    }

    @Test fun `distinct keys retain the correct two native memberships`() {
        val text = branches("INGREDIENTS")
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 3, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val out = source.readText()
        assertTrue("new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in out)
        assertTrue("stacksTo(1).tab(CreativeModeTab.TAB_MATERIALS)" in out)
    }

    @Test fun `final arrays must not be written aliased or exposed`() {
        for (other in listOf(
            "static { MEMBERS[0] = TWO; MEMBERS[1] = ONE; }",
            "static { Collection.MEMBERS[0] = TWO; }",
            "static final Object[] other = MEMBERS;",
            "static Object[] group() { return MEMBERS; }",
            "static void change() { java.util.Arrays.fill(MEMBERS, TWO); }",
            "static { java.util.function.Supplier<Object[]> ref = () -> MEMBERS; }"
        )) {
            rejects(observedShape.replace("@SubscribeEvent", "$other\n    @SubscribeEvent"))
        }
        for (modifier in listOf("public", "protected")) {
            rejects(observedShape.replace("static final RegistryObject<Item>[]", "$modifier static final RegistryObject<Item>[]"))
        }
    }

    @Test fun `peer references and incomplete source sets do not certify the initializer`() {
        val peer = source.resolveSibling("Alias.java")
        val other = "package demo; class Alias { static final Object[] values = Collection.MEMBERS; }"
        peer.parent.createDirectories()
        peer.writeText(other)
        rejects(observedShape)
        assertEquals(other, peer.readText())
        peer.writeText(other.replace("MEMBERS", "MEM" + "\\" + "u0042ERS"))
        rejects(observedShape)
        peer.writeText("package demo; class Alias {}")
        val extra = project.resolve("src/client/java/demo/Other.java")
        extra.parent.createDirectories()
        extra.writeText(other.replace("class Alias", "class Other"))
        rejects(observedShape)
    }

    @Test fun `private fresh array with no escape preserves registration order`() {
        val text = observedShape.replace("static final RegistryObject<Item>[]", "private static final RegistryObject<Item>[]")
            .replace("@SubscribeEvent", "/* MEMBERS[0] is first */ @SubscribeEvent")
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 3, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val output = source.readText()
        assertEquals(2, output.split(".tab(CreativeModeTab.TAB_TOOLS)").size - 1)
        assertTrue("MEMBERS = new RegistryObject[] { ONE, TWO }" in output)
    }

    @Test fun `a later repeated key rejects the whole group before publication`() {
        val first = branches("INGREDIENTS")
        val other = branches("TOOLS_AND_UTILITIES").replace("Collection", "Later").replace("Ours", "LaterItem")
            .replace("contents(", "distribute(")
        setup(first)
        val peer = source.resolveSibling("Later.java")
        peer.writeText(other)
        rejects(first)
        assertEquals(other, peer.readText())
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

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

    private fun unqualified() = observedShape.replace(
        "for (RegistryObject<Item> item : MEMBERS) { event.accept(item); }", "event.accept(ONE);"
    )

    @Test fun `a field can obscure an imported creative key holder`() {
        val helper = """
            class Extra {
                final net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab>
                    TOOLS_AND_UTILITIES = CreativeModeTabs.INGREDIENTS;
            }
        """.trimIndent()
        val peer = source.resolveSibling("Extra.java")
        peer.parent.createDirectories()
        val other = "package demo;\nimport net.minecraft.world.item.CreativeModeTabs;\n$helper"
        peer.writeText(other)
        val field = "private static final Extra CreativeModeTabs = new Extra();"
        val hidden = unqualified().replace("@SubscribeEvent", "$field\n    @SubscribeEvent")
        rejects(hidden)
        assertEquals(other, peer.readText())
        val direct = hidden.replace("Extra CreativeModeTabs =", "Extra alternate =")
        setup(direct)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 2, dry.toString())
        assertEquals(direct, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val after = source.readText()
        assertTrue("new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in after)
        assertTrue("Extra alternate = new Extra();" in after)
        assertEquals(other, peer.readText())
    }

    @Test fun `the inserted tab name cannot resolve to a value or alter another type`() {
        val text = unqualified()
        for (other in listOf(
            "static final Choices CreativeModeTab = new Choices();",
            "static class CreativeModeTab {}",
            "static CreativeModeTab other;",
            "static final class CreativeModeTabs {}"
        )) rejects(text.replace("class Collection {", "class Collection {\n    $other"))
        for (extra in listOf("import static demo.Choices.*;", "import static demo.Choices.CreativeModeTabs;",
            "import static demo.Choices.CreativeModeTab;")) {
            rejects(text.replace("package demo;", "package demo;\n$extra"))
        }
    }

    @Test fun `do not guess enclosing inherited or generic creative owners`() {
        val text = unqualified()
        for (header in listOf("Collection extends Parent", "Collection implements Flags",
            "Collection<CreativeModeTabs>", "Collection<CreativeModeTab>")) {
            rejects(text.replace("class Collection {", "class $header {"))
        }
        rejects(text.replace("static void contents", "static <CreativeModeTabs> void contents"))
        rejects(text.replace("@Mod.EventBusSubscriber", "class Shell {\n@Mod.EventBusSubscriber")
            .replace("public class Collection", "public static class Collection") + "\n}")
    }

    @Test fun `package declaration beats path when checking both tab owners`() {
        val peer = source.resolveSibling("Other.java")
        peer.parent.createDirectories()
        for (name in listOf("CreativeModeTabs", "CreativeModeTab")) {
            val other = "package net.minecraft.world.item; class $name {}"
            peer.writeText(other)
            rejects(unqualified())
            assertEquals(other, peer.readText())
        }
        peer.writeText("package unrelated; class CreativeModeTabs {}")
        val text = unqualified().replace("@SubscribeEvent", "/* static Keys CreativeModeTabs; */ @SubscribeEvent")
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.changes.size == 2 && dry.errors.isEmpty(), dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
    }

    @Test fun `one shadow rejects an otherwise eligible batch`() {
        val first = unqualified()
        val later = first.replace("Collection", "Later").replace("Ours", "Apple")
            .replace("contents(", "arrange(")
            .replace("class Later {", "class Later {\n    static final Object CreativeModeTab = null;")
        val peer = source.resolveSibling("Later.java")
        setup(first)
        peer.writeText(later)
        rejects(first)
        assertEquals(later, peer.readText())
    }

    @Test fun `an explicit native import can keep another use and a plain sibling source set`() {
        val witness = project.resolve("src/test/java/demo/Witness.java")
        witness.parent.createDirectories()
        val code = "package demo; class Witness { static Object CreativeModeTab; }"
        witness.writeText(code)
        val text = unqualified().replace("package demo;", "package demo;\nimport net.minecraft.world.item.CreativeModeTab;")
            .replace("class Collection {", "class Collection {\n    static CreativeModeTab other;")
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.changes.size == 2 && dry.errors.isEmpty(), dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        assertTrue("static CreativeModeTab other;" in source.readText())
        assertEquals(code, witness.readText())
        witness.writeText("package net.minecraft.world.item; class CreativeModeTab {}")
        rejects(text)
    }

    private fun separateRegisters(text: String): String {
        val first = "static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, \"demo\");"
        return text.replace(first, first + "\n    " + first.replace(" ITEMS ", " ALSO "))
            .replace(" TWO = ITEMS.register", " TWO = ALSO.register")
            .replace("@SubscribeEvent", """
                static void bind(net.minecraftforge.eventbus.api.IEventBus bus) {
                    ALSO.register(bus);
                    ITEMS.register(bus);
                }
                @SubscribeEvent
            """.trimIndent())
    }

    @Test fun `field order does not fix the order of two independent queues`() {
        val loop = separateRegisters(observedShape)
        assertTrue(" TWO = ALSO.register" in loop)
        assertTrue(loop.indexOf("ALSO.register(bus)") < loop.indexOf("ITEMS.register(bus)"))
        rejects(loop)
        val direct = unqualified().replace("event.accept(ONE);", "event.accept(ONE); event.accept(TWO);")
        rejects(separateRegisters(direct))
        val reordered = loop.replace("ALSO.register(bus);\n    ITEMS.register(bus);",
            "ITEMS.register(bus);\n    ALSO.register(bus);")
        assertTrue(reordered != loop)
        rejects(reordered)
    }

    @Test fun `same tab in sibling subscribers cannot use structurally equal fields`() {
        val first = unqualified()
        val peer = source.resolveSibling("Other.java")
        val second = first.replace("Collection", "Other").replace("Ours", "Theirs")
            .replace("\"one\"", "\"third\"").replace("\"two\"", "\"fourth\"")
            .replace("contents(", "arrange(")
        setup(first)
        peer.writeText(second)
        rejects(first)
        assertEquals(second, peer.readText())
    }

    @Test fun `different tabs do not require a common queue`() {
        val text = separateRegisters(branches("INGREDIENTS"))
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 3, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val result = source.readText()
        assertTrue("new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in result)
        assertTrue("stacksTo(1).tab(CreativeModeTab.TAB_MATERIALS)" in result)
        assertTrue(result.indexOf("ALSO.register(bus)") < result.indexOf("ITEMS.register(bus)"))
    }

    @Test fun `a mutable or masked registration binding does not prove queue identity`() {
        rejects(observedShape.replace("static final DeferredRegister", "static DeferredRegister"))
        for (name in listOf("DeferredRegister", "ForgeRegistries", "RegistryObject")) {
            rejects(observedShape.replace("class Collection {", "class Collection {\n    static class $name {}"))
            val peer = source.resolveSibling("Foreign.java")
            val changed = "package net.minecraftforge.registries; class $name {}"
            peer.writeText(changed)
            rejects(unqualified())
            assertEquals(changed, peer.readText())
            peer.writeText("package unrelated; class Foreign {}")
        }
    }

    @Test fun `encoded value names cannot pass a literal comparison`() {
        for (id in listOf("CreativeModeTa" + "\\" + "u0062s", "CreativeModeTa" + 0x200B.toChar() + "b")) {
            rejects(unqualified().replace("class Collection {", "class Collection {\n    static Object $id;"))
        }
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

    private fun tabHook(declaration: String) = observedShape
        .replace(
            "import net.minecraft.world.item.Item;",
            "import net.minecraft.world.item.Item;\nimport net.minecraft.world.item.CreativeModeTab;"
        )
        .replace("class Ours extends Item {", "class Ours extends Item {\n    $declaration")

    private fun acceptsTabPeer(text: String, retained: String) {
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 3, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val output = source.readText()
        assertTrue(retained in output && "new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in output, output)
        assertTrue("BuildCreativeModeTabContentsEvent" !in output && "event.accept(" !in output, output)
    }

    @Test fun aNativeTabCollectionHookIsNotANeutralFluentProperty() {
        rejects(tabHook("public java.util.Collection<CreativeModeTab> getCreativeTabs() { return null; }"))
    }

    @Test fun aCovariantTabCollectionCanStillInterceptTheNativeCall() {
        rejects(tabHook("public java.util.List<CreativeModeTab> getCreativeTabs() { return java.util.List.of(); }"))
    }

    @Test fun aNonCollectionHookIsAlsoIncompatibleWithTheNativeSignature() {
        rejects(tabHook("public String getCreativeTabs() { return \"labels\"; }"))
    }

    @Test fun aTabHookOnTheSuperConstructorPathCanHaveObservableEffects() {
        val original = tabHook("").replace("extends Item {", "extends Earlier {")
        rejects(original + "\n" + """

            class Earlier extends Item {
                Earlier(Properties init) { super(init); }
                int reads;
                public java.util.Collection<CreativeModeTab> getCreativeTabs() {
                    reads++;
                    return java.util.List.of();
                }
            }
        """.trimIndent())
    }

    @Test fun aSameNamedOverloadDoesNotOverrideTheNativeGetter() {
        val overload = "public int getCreativeTabs(int year) { return year; }"
        acceptsTabPeer(tabHook(overload), overload)
    }

    @Test fun anUnrelatedItemIsNotPartOfTheTransferredRegistration() {
        val other = "public java.util.Collection<CreativeModeTab> getCreativeTabs() { return null; }"
        val peer = "class Unregistered extends Item { Unregistered(Properties p) { super(p); } $other }"
        acceptsTabPeer(tabHook("") + "\n$peer", other)
    }

    @Test fun aNestedClassDoesNotOverrideTheRegisteredItemGetter() {
        val nested = "static class Helper { String getCreativeTabs() { return \"local\"; } }"
        acceptsTabPeer(tabHook(nested), nested)
    }

    @Test fun aFixedRecipeCategoryDoesNotNeedToTransferASubscriber() {
        val parser = com.github.javaparser.JavaParser()
        val registry = parser.parse("""
            package demo;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            class Catalog {
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                static final RegistryObject<Item> PAPER = ITEMS.register("paper",
                    () -> new Paper(new Item.Properties().tab(CreativeModeTab.TAB_MATERIALS)));
            }
        """.trimIndent()).result.orElseThrow()
        val item = parser.parse("""
            package demo;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.CreativeModeTab;
            class Paper extends Item {
                Paper(Properties init) { super(init); }
                public java.util.Collection<CreativeModeTab> getCreativeTabs() { return java.util.List.of(); }
            }
        """.trimIndent()).result.orElseThrow()
        val proof = Forge1192CreativeTabMembership.nativeResults(listOf(registry, item), registry, setOf("PAPER"), "\"demo\"")
        assertEquals(mapOf("PAPER" to "paper"), proof)
    }

    private val tabContract =
        "default java.util.Collection<CreativeModeTab> getCreativeTabs() { return java.util.List.of(); }"

    private fun implementsTab(name: String, declarations: String) =
        tabHook("").replace("Ours extends Item", "Ours extends Item implements $name") + "\n$declarations"

    @Test fun anotherDefaultInterfaceCanConflictWithTheTargetForgeItem() {
        rejects(implementsTab("Tabs", "interface Tabs { $tabContract }"))
    }

    @Test fun aParentItemCanInheritTheConflictingDefaultIndirectly() {
        val child = tabHook("").replace("Ours extends Item", "Ours extends Earlier")
        rejects(child + "\n" + """
            class Earlier extends Item implements Labels {
                Earlier(Properties init) { super(init); }
            }
            interface Labels extends Tabs {}
            interface Tabs { $tabContract }
        """.trimIndent())
    }

    @Test fun anImportedInterfaceResolvesItsOwnPackageBeforeCheckingSuperinterfaces() {
        val peer = project.resolve("src/main/java/paper/Marker.java")
        peer.parent.createDirectories()
        peer.writeText("""
            package paper;
            import net.minecraft.world.item.CreativeModeTab;
            public interface Marker extends Tabs {}
            interface Tabs { $tabContract }
        """.trimIndent())
        val registry = implementsTab("Marker", "interface Tabs {}")
        rejects(registry.replace("package demo;", "package demo;\nimport paper.Marker;"))
    }

    @Test fun unknownInterfaceParentsCannotCertifyTheNativeTabDispatch() {
        rejects(implementsTab("Marker", "interface Marker extends missing.Base {}"))
    }

    @Test fun aQualifiedMarkerWithTheSameSimpleNameAsAPeerDoesNotConflict() {
        val peer = project.resolve("src/main/java/paper/Tabs.java")
        peer.parent.createDirectories()
        peer.writeText("package paper; public interface Tabs {}")
        val registry = implementsTab("paper.Tabs", "interface Tabs { $tabContract }")
        acceptsTabPeer(registry, "implements paper.Tabs")
    }

    @Test fun staticAndPrivateInterfaceHelpersAreNotInheritedByTheItem() {
        val static = "interface A { static int getCreativeTabs() { return 1; } }"
        val privateHelper = "interface B { private int getCreativeTabs() { return 2; } }"
        acceptsTabPeer(implementsTab("A, B", "$static\n$privateHelper"), privateHelper)
    }

    @Test fun anInheritedOverloadDoesNotSupplyTheNativeNoArgMethod() {
        val overload = "default int getCreativeTabs(int year) { return year; }"
        acceptsTabPeer(implementsTab("Tabs", "interface Tabs { $overload }"), overload)
    }

    @Test fun aDiamondOfPlainMarkerInterfacesCanStillTransferMembership() {
        val markers = "interface Left extends Shared {} interface Right extends Shared {} interface Shared {}"
        acceptsTabPeer(implementsTab("Left, Right", markers), "implements Left, Right")
    }

    private fun markerImport(declaration: String, keep: Boolean) {
        val text = observedShape.replace("public class Collection {", "public class Collection {\n    $declaration")
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(3, dry.changes.size)
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val output = source.readText()
        assertTrue(declaration in output, output)
        assertTrue("BuildCreativeModeTabContentsEvent" !in output, output)
        assertTrue("new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in output, output)
        val marker = "import net.minecraftforge.eventbus.api.SubscribeEvent;"
        assertEquals(if (keep) 1 else 0, output.lineSequence().count { it.trim() == marker }, output)
    }

    @Test fun retainsTheMarkerImportForClassLiterals() =
        markerImport("static final Class<?> TOKEN = SubscribeEvent.class;", true)

    @Test fun retainsTheMarkerImportForParameterTypes() =
        markerImport("static boolean present(SubscribeEvent marker) { return marker != null; }", true)

    @Test fun retainsTheMarkerImportForTypeArguments() =
        markerImport("static final java.util.List<SubscribeEvent> HANDLERS = java.util.List.of();", true)

    @Test fun retainsTheMarkerImportForAnnotationArrays() =
        markerImport("static SubscribeEvent[] markers;", true)

    @Test fun retainsTheMarkerImportForBounds() =
        markerImport("static <T extends SubscribeEvent> T keep(T arg) { return arg; }", true)

    @Test fun retainsTheMarkerImportForAnotherEventHandler() =
        markerImport("@SubscribeEvent public static void register(net.minecraftforge.registries.RegisterEvent event) {}", true)

    @Test fun dropsTheMarkerImportForAQualifiedReferenceAlone() =
        markerImport("static final Class<?> TOKEN = net.minecraftforge.eventbus.api.SubscribeEvent.class;", false)

    @Test fun dropsTheMarkerImportForAnUnrelatedLiteral() =
        markerImport("static final String TOKEN = \"SubscribeEvent\";", false)

    @Test fun dropsTheMarkerImportForAnUnrelatedValue() =
        markerImport("static final int SubscribeEvent = 1;", false)

    private fun retainedTabType(declaration: String) {
        val text = observedShape + "\n" + declaration
        acceptsTabPeer(text, declaration)
    }

    @Test fun aSimpleSourceTabFieldRequiresTheRemovedType() =
        rejects(observedShape + "\nclass Other { CreativeModeTabs marker; }")

    @Test fun aSourceTabTypeArgumentRequiresTheRemovedType() =
        rejects(observedShape + "\nclass Other { java.util.List<CreativeModeTabs> entries; }")

    @Test fun aSourceTabArrayRequiresTheRemovedType() =
        rejects(observedShape + "\nclass Other { CreativeModeTabs[] entries; }")

    @Test fun aFullyQualifiedTabTypeStillNeedsTheMissingApi() =
        rejects(observedShape + "\nclass Other { net.minecraft.world.item.CreativeModeTabs marker; }")

    @Test fun aNestedNameDoesNotShadowTheTypeInTheEnclosingHeader() =
        rejects(observedShape + "\nclass Other extends java.util.ArrayList<CreativeModeTabs> { class CreativeModeTabs {} }")

    @Test fun aLaterLocalTypeCannotBindAnEarlierReference() =
        rejects(observedShape + "\nclass Other { void f() { CreativeModeTabs first; class CreativeModeTabs {} } }")

    @Test fun aQualifiedNestedProjectTabTypeIsUnrelated() =
        retainedTabType("class Other { static class CreativeModeTabs {} Other.CreativeModeTabs field; }")

    @Test fun aMemberTypeShadowsTheImportInItsClassBody() =
        retainedTabType("class Other { CreativeModeTabs field; static class CreativeModeTabs {} }")

    @Test fun aMethodTypeParameterIsNotTheTabRegistry() =
        retainedTabType("class Other { <CreativeModeTabs> CreativeModeTabs keep(CreativeModeTabs value) { return value; } }")

    @Test fun aClassTypeParameterIsNotTheTabRegistry() =
        retainedTabType("class Other<CreativeModeTabs> { CreativeModeTabs field; }")

    @Test fun anEarlierLocalTypeDoesBindAFollowingReference() =
        retainedTabType("class Other { void f() { class CreativeModeTabs {} CreativeModeTabs local; } }")

    @Test fun aLocalRecordWithTheSameNameIsAProjectType() =
        retainedTabType("class Other { void f() { record CreativeModeTabs(int key) {} CreativeModeTabs local; } }")

    @Test fun anonymousMembersAreInScopeInTheAnonymousBody() =
        retainedTabType("class Other { Object info = new Object() { class CreativeModeTabs {} CreativeModeTabs field; }; }")

    @Test fun enumConstantMembersAreInScopeInTheConstantBody() =
        retainedTabType("enum Other { FIRST { class CreativeModeTabs {} CreativeModeTabs field; } }")

    @Test fun noTypeDependencyIsInferredFromAString() =
        retainedTabType("class Other { String label = \"CreativeModeTabs\"; }")

    private fun subscriberMember(member: String) =
        observedShape.replace("public class Collection {", "public class Collection {\n    $member")

    private fun subscriberPeer(pkg: String, name: String, declaration: String) {
        val other = project.resolve("src/main/java/" + pkg.replace('.', '/') + "/$name.java")
        other.parent.createDirectories()
        other.writeText("package $pkg;\n$declaration\n")
    }

    @Test fun aMemberAnnotationOverridesAnExplicitForgeMarkerImport() =
        rejects(subscriberMember("@interface SubscribeEvent {}"))

    @Test fun aLaterMemberAnnotationAlsoBindsTheEarlierHandler() =
        rejects(observedShape.replace("}\nclass Ours", "    @interface SubscribeEvent {}\n}\nclass Ours"))

    @Test fun anIndependentEventAnnotationIsNotAForgeSubscriber() =
        rejects(observedShape.replace("net.minecraftforge.eventbus.api.SubscribeEvent", "example.SubscribeEvent"))

    @Test fun conflictingExplicitMarkerImportsAreNotAProof() =
        rejects(observedShape.replace("package demo;", "package demo;\nimport example.SubscribeEvent;"))

    @Test fun aProjectDeclarationCanOccupyTheExactSubscriberOwner() {
        subscriberPeer("net.minecraftforge.eventbus.api", "SubscribeEvent", "public @interface SubscribeEvent {}")
        rejects(observedShape)
    }

    @Test fun aProjectDeclarationCanOccupyTheExactBusOwner() {
        subscriberPeer("net.minecraftforge.fml.common", "Mod", "public @interface Mod {}")
        rejects(observedShape)
    }

    @Test fun aProjectDeclarationCanOccupyTheExactEventOwner() {
        val name = "BuildCreativeModeTabContentsEvent"
        subscriberPeer("net.minecraftforge.event", name, "public class $name {}")
        rejects(observedShape)
    }

    @Test fun anExplicitMarkerImportWinsOverAnotherUnitInTheSamePackage() {
        subscriberPeer("demo", "SubscribeEvent", "public @interface SubscribeEvent {}")
        acceptsTabPeer(observedShape, "public class Collection")
    }

    @Test fun aMarkerInTheBodyOfANestedClassDoesNotRebindTheOuterHandler() {
        val other = "static class Helper { @interface SubscribeEvent {} }"
        acceptsTabPeer(subscriberMember(other), other)
    }

    @Test fun aSiblingTypeHasItsOwnMarkerScope() =
        retainedTabType("class Other { @interface SubscribeEvent {} }")

    @Test fun aSameNamedFieldIsNotAnAnnotationType() {
        val field = "static String SubscribeEvent;"
        acceptsTabPeer(subscriberMember(field), field)
    }

    @Test fun anotherPackageCanDeclareAnUnrelatedBusType() {
        subscriberPeer("addon", "Mod", "public @interface Mod {}")
        acceptsTabPeer(observedShape, "public class Collection")
    }

    private fun tabCondition(expression: String) =
        observedShape.replace("event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES", expression)

    private fun acceptsGrouped(expression: String) =
        acceptsTabPeer(tabCondition(expression), "stacksTo(1).tab(CreativeModeTab.TAB_TOOLS)")

    @Test fun theEntireNativeKeyPredicateMayBeGrouped() =
        acceptsGrouped("(event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES)")

    @Test fun aGroupedKeyLookupStillReadsFromTheEvent() =
        acceptsGrouped("(event.getTabKey()) == CreativeModeTabs.TOOLS_AND_UTILITIES")

    @Test fun aGroupedEventReceiverRetainsItsBinding() =
        acceptsGrouped("(event).getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES")

    @Test fun theNativeTabKeyMayBeGrouped() =
        acceptsGrouped("event.getTabKey() == (CreativeModeTabs.TOOLS_AND_UTILITIES)")

    @Test fun repeatedGroupingDoesNotChangeEitherNativeMembership() =
        acceptsGrouped("((((event)).getTabKey()) == ((CreativeModeTabs.TOOLS_AND_UTILITIES)))")

    @Test fun aSubscriberWithEmptyParenthesesHasNoExplicitSettings() =
        acceptsTabPeer(observedShape.replace("@SubscribeEvent", "@SubscribeEvent()"), "public class Collection")

    @Test fun staticMembershipCannotRetainExplicitEventPriority() =
        rejects(observedShape.replace("@SubscribeEvent", "@SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)"))

    @Test fun doNotDiscardExplicitCancellationSettings() =
        rejects(observedShape.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)"))

    @Test fun aGroupedComparisonCannotInvertTheSelectedCategory() =
        rejects(tabCondition("(event.getTabKey() != CreativeModeTabs.TOOLS_AND_UTILITIES)"))

    @Test fun aGroupedPredicateCannotIncludeAnExtraEvaluation() =
        rejects(tabCondition("(event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES && event != null)"))

    @Test fun groupingDoesNotJustifyAReorderedComparison() =
        rejects(tabCondition("((CreativeModeTabs.TOOLS_AND_UTILITIES) == event.getTabKey())"))

    @Test fun aGroupedHelperCallIsNotTheEventParameter() =
        rejects(tabCondition("(java.util.Objects.requireNonNull(event)).getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES"))

    @Test fun groupingCannotHideDuplicateKeysInAnElseChain() =
        rejects(branches("TOOLS_AND_UTILITIES").replace("else if (event.getTabKey()", "else if ((event).getTabKey()"))

    @Test fun aSecondGroupedNativeBranchKeepsItsOwnKey() {
        val text = branches("INGREDIENTS").replace("CreativeModeTabs.INGREDIENTS", "((CreativeModeTabs.INGREDIENTS))")
        acceptsTabPeer(text, "stacksTo(1).tab(CreativeModeTab.TAB_MATERIALS)")
    }

    private val eventPeer = "static class BuildCreativeModeTabContentsEvent { " +
        "Object getTabKey() { return null; } void accept(Object value) {} }"

    private fun keepsEventPeer(peer: String) {
        val text = observedShape + "\n" + peer
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 3, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val out = source.readText()
        assertTrue(peer in out && "import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;" !in out, out)
        assertTrue("event.accept(" !in out && "@SubscribeEvent" !in out, out)
        assertTrue("new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in out, out)
        assertTrue("stacksTo(1).tab(CreativeModeTab.TAB_TOOLS)" in out, out)
        val again = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(again.errors.isEmpty() && again.changes.isEmpty(), again.toString())
        assertEquals(again, Forge1192CreativeTabMembership.apply(project))
        assertEquals(out, source.readText())
    }

    @Test fun aMemberCanShadowTheImportedEventParameter() =
        rejects(subscriberMember(eventPeer))

    @Test fun aLaterMemberTypeCanAlsoBindTheEventParameter() =
        rejects(observedShape.replace("}\nclass Ours", "    $eventPeer\n}\nclass Ours"))

    @Test fun aFieldInAnotherClassCanStillNeedTheEventImport() =
        rejects(observedShape + "\nclass Other { BuildCreativeModeTabContentsEvent pending; }")

    @Test fun aFullyQualifiedForgeEventCannotSurviveTransfer() =
        rejects(observedShape + "\nclass Other { net.minecraftforge.event.BuildCreativeModeTabContentsEvent pending; }")

    @Test fun aClassLiteralCanStillNeedTheSourceEventType() =
        rejects(observedShape + "\nclass Other { Class<?> key = BuildCreativeModeTabContentsEvent.class; }")

    @Test fun aTypeArgumentCanStillNeedTheSourceEventType() =
        rejects(observedShape + "\nclass Other { java.util.List<BuildCreativeModeTabContentsEvent> events; }")

    @Test fun aMethodReferenceIsNotInertEventText() =
        rejects(observedShape + "\nclass Other { String probe(BuildCreativeModeTabContentsEvent event) { " +
            "java.util.function.Function<BuildCreativeModeTabContentsEvent, ?> key = BuildCreativeModeTabContentsEvent::getTabKey; " +
            "return key.apply(event).toString(); } }")

    @Test fun anotherOwnerCanHaveItsOwnEventClass() =
        keepsEventPeer("class Other { $eventPeer BuildCreativeModeTabContentsEvent local; }")

    @Test fun aNestedHelperCanUseItsOwnEventType() =
        keepsEventPeer("class Other { static class Helper { $eventPeer BuildCreativeModeTabContentsEvent local; } }")

    @Test fun eventTextDoesNotRequireAnEventClass() =
        keepsEventPeer("class Other { String label = \"BuildCreativeModeTabContentsEvent\"; }")

    @Test fun anEventCommentIsNotATargetTypeDependency() =
        keepsEventPeer("class Other {\n    // BuildCreativeModeTabContentsEvent\n}")

    @Test fun aLongerIdentifierIsNotAnEventTypeDependency() =
        keepsEventPeer("class Other { static class BuildCreativeModeTabContentsEventView {} }")

    private fun directMember(expression: String) =
        branches("INGREDIENTS").replace("event.accept(ONE)", expression)

    private fun acceptsDirectMember(expression: String) =
        acceptsTabPeer(directMember(expression), "stacksTo(1).tab(CreativeModeTab.TAB_MATERIALS)")

    @Test fun aStaticRegistryMemberMayNameItsDeclaringClass() =
        acceptsDirectMember("event.accept(Collection.ONE)")

    @Test fun groupedRegistryArgumentsStillNameTheSameItem() =
        acceptsDirectMember("event.accept(((ONE)))")

    @Test fun groupedEventReceiversStillNameTheParameter() =
        acceptsDirectMember("((event)).accept(ONE)")

    @Test fun groupedStaticMembersUseTheirOwnTabAcrossTwoBranches() =
        acceptsTabPeer(
            directMember("(event).accept(((Collection.ONE)))")
                .replace("event.accept(TWO)", "((event)).accept((Collection.TWO))"),
            "stacksTo(1).tab(CreativeModeTab.TAB_MATERIALS)"
        )

    @Test fun aFieldOnAnUnrelatedClassDoesNotCaptureAStaticMember() =
        acceptsTabPeer(directMember("event.accept(Collection.ONE)") + "\nclass Other { int Collection; }", "int Collection;")

    private val alternateMember = "class Other { final RegistryObject<Item> ONE = Collection.TWO; }"

    @Test fun aValueCanHideTheNameOfTheDeclaringClass() =
        rejects(directMember("event.accept(Collection.ONE)")
            .replace("    @SubscribeEvent", "    static final Other Collection = new Other();\n    @SubscribeEvent") +
            "\n$alternateMember")

    @Test fun aLaterFieldCanAlsoHideTheDeclaringClass() =
        rejects(directMember("event.accept(Collection.ONE)")
            .replace("}\nclass Ours", "    static final Other Collection = new Other();\n}\nclass Ours") +
            "\n$alternateMember")

    @Test fun aStaticImportCanHideTheNameOfTheDeclaringClass() =
        rejects(directMember("event.accept(Collection.ONE)")
            .replace("package demo;", "package demo;\nimport static demo.Holder.Collection;") +
            "\n$alternateMember\nclass Holder { static final Other Collection = new Other(); }")

    @Test fun aSameNamedRegistryObjectOnAnotherTypeIsNotALocalMember() =
        rejects(directMember("event.accept(Other.ONE)") +
            "\nclass Other { static final RegistryObject<Item> ONE = Collection.TWO; }")

    @Test fun aFactoryMustNotDisappearFromTheRegistryArgument() =
        rejects(directMember("event.accept(find().ONE)")
            .replace("    @SubscribeEvent", "    static int reads; static Other find() { reads++; return new Other(); }\n    @SubscribeEvent") +
            "\n$alternateMember")

    @Test fun anEvaluatedReceiverIsNotJustEventGrouping() =
        rejects(directMember("(java.util.Objects.requireNonNull(event)).accept(Collection.ONE)"))

    @Test fun aGroupedConditionalIsNotARegistryMemberReference() =
        rejects(directMember("event.accept((event != null ? Collection.ONE : TWO))"))

    @Test fun aQualifiedRepeatedMembershipIsStillRejected() =
        rejects(directMember("event.accept(Collection.ONE)").replace("event.accept(TWO)", "event.accept(ONE)"))

    @Test fun aStaticFieldIsNotTheCurrentLoopElement() =
        rejects(observedShape.replace("event.accept(item)", "event.accept(Collection.ONE)"))

    private fun keepsTabAccess(declaration: String) {
        val text = observedShape + "\nclass Other {\n    $declaration\n}"
        acceptsTabPeer(text, declaration)
        val output = source.readText()
        assertTrue("import net.minecraft.world.item.CreativeModeTabs;" !in output, output)
        val again = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(again.errors.isEmpty() && again.changes.isEmpty(), again.toString())
        assertEquals(again, Forge1192CreativeTabMembership.apply(project))
        assertEquals(output, source.readText())
    }

    @Test fun aSpaceBeforeTheDotDoesNotRemoveARegistryDependency() =
        rejects(observedShape + "\nclass Other { Object key = CreativeModeTabs . INGREDIENTS; }")

    @Test fun anInterveningCommentCannotHideTheTabQualifier() =
        rejects(observedShape + "\nclass Other { Object key = CreativeModeTabs/* key */.INGREDIENTS; }")

    @Test fun aLineBreakInTheRegistryAccessStillRequiresTheType() =
        rejects(observedShape + "\nclass Other { Object key = CreativeModeTabs\n    .INGREDIENTS; }")

    @Test fun aQualifiedTabAccessStillDependsOnTheSourceApi() =
        rejects(observedShape + "\nclass Other { Object key = net.minecraft.world.item.CreativeModeTabs .INGREDIENTS; }")

    @Test fun aStaticImportDoesNotMoveWithTheSubscriber() =
        rejects(observedShape.replace("package demo;", "package demo;\nimport static net.minecraft.world.item.CreativeModeTabs.INGREDIENTS;") +
            "\nclass Other { Object key = INGREDIENTS; }")

    @Test fun anExplicitConstructorArgumentIsARealRead() =
        rejects(observedShape + "\nclass Other { Other() { this(CreativeModeTabs .INGREDIENTS); } Other(Object key) {} }")

    @Test fun aRegistryQualifierInAnInitializerBeforeALocalTypeIsStillLive() =
        rejects(observedShape + "\nclass Other { void f() { Object key = CreativeModeTabs .INGREDIENTS; class CreativeModeTabs {} } }")

    @Test fun anOwnerQualifiedItemDoesNotExcuseAnotherTabRead() =
        rejects(directMember("event.accept(Collection.ONE)") + "\nclass Other { Object key = CreativeModeTabs .INGREDIENTS; }")

    @Test fun theTabAccessInAStringIsNotARegistryDependency() =
        keepsTabAccess("String note = \"CreativeModeTabs.INGREDIENTS\";")

    @Test fun theTabAccessInACommentIsNotARegistryDependency() =
        keepsTabAccess("// CreativeModeTabs.INGREDIENTS is an example.")

    @Test fun theSuffixOfALongerTabNameIsNotTheRegistry() =
        keepsTabAccess("static class OwnCreativeModeTabs { static int INGREDIENTS; } int key = OwnCreativeModeTabs.INGREDIENTS;")

    @Test fun aMemberTypeCanOwnItsOwnTabField() =
        keepsTabAccess("static class CreativeModeTabs { static int INGREDIENTS; } int key = CreativeModeTabs.INGREDIENTS;")

    @Test fun aLaterMemberTypeCanOwnAnEarlierFieldRead() =
        keepsTabAccess("int key = CreativeModeTabs.INGREDIENTS; static class CreativeModeTabs { static int INGREDIENTS; }")

    @Test fun aLocalTypeCanOwnAFollowingTabRead() =
        keepsTabAccess("int key() { class CreativeModeTabs { static final int INGREDIENTS = 2; } return CreativeModeTabs.INGREDIENTS; }")

    private fun listShape(factory: String = "List.of(ONE, TWO)", visibility: String = "private ") =
        observedShape
            .replace("package demo;", "package demo;\nimport java.util.List;")
            .replace("static final RegistryObject<Item>[] MEMBERS = new RegistryObject[] { ONE, TWO };",
                visibility + "static final List<RegistryObject<Item>> MEMBERS = $factory;")

    @Test fun anImmutableGroupMatchesTheSameDirectMembersExactly() {
        val text = listShape()
        val direct = text.replace("for (RegistryObject<Item> item : MEMBERS) { event.accept(item); }",
            "event.accept(ONE); event.accept(TWO);")
        acceptsTabPeer(direct, "List.of(ONE, TWO)")
        val expected = source.readText()
        acceptsTabPeer(text, "List.of(ONE, TWO)")
        assertEquals(expected, source.readText())
        assertTrue("stacksTo(1).tab(CreativeModeTab.TAB_TOOLS)" in expected, expected)
        val again = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(again.errors.isEmpty() && again.changes.isEmpty(), again.toString())
        assertEquals(again, Forge1192CreativeTabMembership.apply(project))
        assertEquals(expected, source.readText())
    }

    @Test fun keepThePublicImmutableFieldAndItsExternalRead() {
        val peer = "class Other { int size() { return Collection.MEMBERS.size(); } }"
        acceptsTabPeer(listShape(visibility = "public ") + "\n$peer", peer)
        assertTrue("public static final List<RegistryObject<Item>> MEMBERS = List.of(ONE, TWO);" in source.readText())
    }

    @Test fun aVarLoopStillReadsTheImmutableListElement() =
        acceptsTabPeer(listShape(visibility = "").replace("for (RegistryObject<Item> item", "for (var item"),
            "List.of(ONE, TWO)")

    @Test fun doNotGiveAnUnlistedRegistrationANativeTab() {
        val text = listShape("List.of(ONE)")
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 2, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val out = source.readText()
        assertTrue("new Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in out, out)
        assertTrue("new Item(new Item.Properties().stacksTo(1))" in out, out)
        assertTrue("List.of(ONE)" in out && "event.accept(" !in out, out)
    }

    @Test fun anUnrelatedValueNamedListDoesNotRebindTheFieldInitializer() =
        acceptsTabPeer(listShape() + "\nclass Other { int List; }", "int List;")

    @Test fun aMutableCopyOfAnImmutableListIsStillMutable() =
        rejects(listShape("new java.util.ArrayList<>(List.of(ONE, TWO))"))

    @Test fun aFixedSizeViewStillAllowsReplacement() =
        rejects(listShape("java.util.Arrays.asList(ONE, TWO)"))

    @Test fun aNonFinalReferenceCanBeReplaced() =
        rejects(listShape().replace("static final List<", "static List<"))

    @Test fun aFactoryValueCanHideTheJdkListType() {
        val text = listShape().replace("    private static final List<",
            "    static final Factory List = new Factory();\n    private static final List<")
        rejects(text + "\nclass Factory { List<RegistryObject<Item>> of(RegistryObject<Item> one, " +
            "RegistryObject<Item> two) { return List.of(two, one); } }")
    }

    @Test fun aListMemberTypeCanDefineItsOwnFactory() =
        rejects(listShape().replace("public class Collection {", "public class Collection {\n" +
            "    static class List<E> extends java.util.ArrayList<E> { " +
            "static <T> List<T> of(T a, T b) { List<T> l = new List<>(); l.add(b); l.add(a); return l; } }"))

    @Test fun aLocalAliasIsNotAFreshRegistryDeclaration() =
        rejects(listShape("List.of(ALIAS, TWO)").replace("    private static final List<",
            "    static final RegistryObject<Item> ALIAS = ONE;\n    private static final List<"))

    @Test fun aComputedListElementIsNotAnUnconditionalLocalRegistration() =
        rejects(listShape("List.of(ONE, choose())").replace("    private static final List<",
            "    static int reads; static RegistryObject<Item> choose() { reads++; return TWO; }\n    private static final List<"))

    @Test fun doNotEraseANullElementCheck() = rejects(listShape("List.of(ONE, null)"))

    @Test fun anImmutableListStillHasAnEncounterOrder() = rejects(listShape("List.of(TWO, ONE)"))

    @Test fun duplicateMembersDoNotBecomeOneNativeTab() = rejects(listShape("List.of(ONE, ONE)"))

    @Test fun theSubscriberMustAcceptTheCurrentListElement() =
        rejects(listShape().replace("event.accept(item);", "event.accept(ONE);"))

    @Test fun anExposedArrayStillHasNoImmutableMembershipProof() =
        rejects(observedShape.replace("static final RegistryObject<Item>[]", "public static final RegistryObject<Item>[]") +
            "\nclass Other { void mutate() { Collection.MEMBERS[0] = Collection.TWO; } }")

    @Test fun theListProofRequiresTheActualJdkOwner() {
        subscriberPeer("java.util", "List", "public class List<E> {}")
        rejects(listShape())
        acceptsTabPeer(observedShape, "RegistryObject<Item>[] MEMBERS")
    }

    private fun listLoop(read: String, call: String = "event.accept(item);") =
        listShape().replace("item : MEMBERS) { event.accept(item);", "item : $read) { $call")

    private fun listDeclaration(text: String, extra: String) =
        text.replace("    private static final List<", "    $extra\n    private static final List<")

    @Test fun aSubscriberQualifiedFixedGroupMatchesTheBareProofByteForByte() {
        acceptsTabPeer(listShape(), "List.of(ONE, TWO)")
        val expected = source.readText()
        acceptsTabPeer(listLoop("Collection.MEMBERS"), "List.of(ONE, TWO)")
        assertEquals(expected, source.readText())
    }

    @Test fun groupingTheListDoesNotChangeItsIdentity() =
        acceptsTabPeer(listLoop("((MEMBERS))"), "List.of(ONE, TWO)")

    @Test fun aGroupedEventAndElementStillUseTheirExactDeclarations() =
        acceptsTabPeer(listLoop("MEMBERS", "((event)).accept(((item)));"), "List.of(ONE, TWO)")

    @Test fun anInferredGroupedLoopKeepsOutsideReadsAndTheInitializer() {
        val peer = "class Other { int size() { return Collection.MEMBERS.size(); } }"
        val text = listLoop("(Collection.MEMBERS)", "(event).accept((item));")
            .replace("for (RegistryObject<Item> item", "for (final var item")
            .replace("private static final List<", "public static final List<")
        acceptsTabPeer(text + "\n$peer", peer)
        assertTrue("public static final List<RegistryObject<Item>> MEMBERS = List.of(ONE, TWO);" in source.readText())
    }

    @Test fun anUnusedTypeMaskCannotRebindABareGroup() {
        val field = "static final Other Collection = new Other();"
        acceptsTabPeer(listDeclaration(listLoop("(MEMBERS)"), field) + "\nclass Other {}", field)
    }

    @Test fun aFieldCanMaskTheSubscriberClassInsideAnEnhancedLoop() {
        val peer = "class Other { final List<RegistryObject<Item>> MEMBERS = List.of(); }"
        val text = listDeclaration(listLoop("Collection.MEMBERS"), "static final Other Collection = new Other();")
        rejects(text + "\n$peer")
    }

    @Test fun aDifferentListOwnerCannotSelectTheSubscriberGroup() =
        rejects(listLoop("Other.MEMBERS") +
            "\nclass Other { static final List<RegistryObject<Item>> MEMBERS = List.of(); }")

    @Test fun aStaticReadStillEvaluatesItsPrimary() =
        rejects(listDeclaration(listLoop("probe().MEMBERS"),
            "static int reads; static Collection probe() { reads++; return null; }"))

    @Test fun doNotDropAListGetterEvenWhenItReturnsTheSameObject() =
        rejects(listDeclaration(listLoop("lookup()"),
            "static int reads; static List<RegistryObject<Item>> lookup() { reads++; return MEMBERS; }"))

    @Test fun aGroupedElementMustNotResolveToAFieldInstead() =
        rejects(listLoop("Collection.MEMBERS", "(event).accept((ONE));"))

    @Test fun anElementProducingCallIsNotJustGrouping() =
        rejects(listDeclaration(listLoop("Collection.MEMBERS", "event.accept((wrap(item)));"),
            "static int reads; static RegistryObject<Item> wrap(RegistryObject<Item> v) { reads++; return v; }"))

    @Test fun aComputedEventReceiverMustStillBeEvaluated() =
        rejects(listDeclaration(listLoop("Collection.MEMBERS", "receiver(event).accept(item);"),
            "static int reads; static BuildCreativeModeTabContentsEvent receiver(BuildCreativeModeTabContentsEvent e) " +
            "{ reads++; return e; }"))

    @Test fun groupingAnArrayDoesNotProveItImmutable() =
        rejects(observedShape.replace("item : MEMBERS", "item : (MEMBERS)") +
            "\nclass Other { void mutate() { Collection.MEMBERS[0] = Collection.TWO; } }")

    @Test fun qualifyingAnExposedArrayCannotBypassTheArrayReadGuard() =
        rejects(observedShape.replace("item : MEMBERS", "item : Collection.MEMBERS")
            .replace("static final RegistryObject<Item>[]", "public static final RegistryObject<Item>[]"))

    @Test fun theQualifierCannotHideFactoryAmbiguity() =
        rejects(listDeclaration(listLoop("(Collection.MEMBERS)"), "static final Factory List = new Factory();") +
            "\nclass Factory { List<RegistryObject<Item>> of(RegistryObject<Item> a, RegistryObject<Item> b) " +
            "{ return List.of(b, a); } }")

    @Test fun aQualifiedFixedListStillHasAProvenRegistrationOrder() =
        rejects(listLoop("Collection.MEMBERS").replace("List.of(ONE, TWO)", "List.of(TWO, ONE)"))

    private val discardedConstructor =
        "static class Ours extends Item { Ours(Item.Properties input) { super(new Item.Properties()); } }"

    private fun constructorMember(text: String, member: String = discardedConstructor) =
        text.replace("public class Collection {", "public class Collection {\n    $member")

    @Test fun aNestedItemInsteadOfTheProvedTopLevelConstructorBlocksDirectMembers() =
        rejects(constructorMember(observedShape.replace(
            "for (RegistryObject<Item> item : MEMBERS) { event.accept(item); }", "event.accept(ONE);")))

    @Test fun aLaterMemberTypeAlsoShadowsTheEarlierRegistration() =
        rejects(observedShape.replace("}\nclass Ours", "    $discardedConstructor\n}\nclass Ours"))

    @Test fun aFixedListCannotApproveAnUnprovedMemberConstructor() =
        rejects(constructorMember(listShape()))

    @Test fun aQualifiedLoopStillChecksTheConstructorBinding() =
        rejects(constructorMember(listLoop("Collection.MEMBERS")))

    @Test fun aMemberThatAppearsToForwardIsNotATopLevelOwnerProof() =
        rejects(constructorMember(listShape(), discardedConstructor.replace("new Item.Properties()", "input")))

    @Test fun aStaticImportCanSelectAConstructorFromAnotherType() {
        subscriberPeer("demo", "Ours",
            "import net.minecraft.world.item.Item; public class Ours extends Item { public Ours(Properties p) { super(p); } }")
        subscriberPeer("demo", "Factory",
            "import net.minecraft.world.item.Item; public class Factory { public $discardedConstructor }")
        rejects(listShape().substringBefore("class Ours extends Item")
            .replace("package demo;", "package demo;\nimport static demo.Factory.Ours;"))
    }

    @Test fun anOuterInstanceCreationIsNotTheProvedTopLevelConstructor() {
        val outer = "class Enclosing { " + discardedConstructor.removePrefix("static ") + " }"
        rejects(listShape().replace("new Ours(props())", "new Enclosing().new Ours(props())") + "\n$outer")
    }

    @Test fun aDiscardedOwnerPrimaryCannotHideBehindAConstructor() {
        val outer = "class Enclosing { " + discardedConstructor.removePrefix("static ") + " }"
        val text = listDeclaration(listLoop("Collection.MEMBERS"),
            "static int reads; static Enclosing outer() { reads++; return new Enclosing(); }")
        rejects(text.replace("new Ours(props())", "outer().new Ours(props())") + "\n$outer")
    }

    @Test fun anUnrelatedClassMayDeclareItsOwnItemWithTheSameSimpleName() {
        val peer = "class Other { $discardedConstructor }"
        acceptsTabPeer(listLoop("Collection.MEMBERS") + "\n$peer", peer)
    }

    @Test fun anUnrelatedValueDoesNotMaskAConstructorType() =
        acceptsTabPeer(constructorMember(listShape(), "static int Ours;"), "static int Ours;")

    @Test fun aPackageQualifiedConstructorStillUsesTheRealTopLevelClass() {
        val text = constructorMember(listShape()).replace("new Ours(props())", "new demo.Ours(props())")
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 3, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val result = source.readText()
        assertTrue(discardedConstructor in result && "new demo.Ours(props().tab(CreativeModeTab.TAB_TOOLS))" in result)
        assertTrue("event.accept(" !in result)
    }

    @Test fun aMemberCanOccupyThePackagePrefixOfAQualifiedConstructor() =
        rejects(constructorMember(listShape(), "static class demo { $discardedConstructor }")
            .replace("new Ours(props())", "new demo.Ours(props())"))

    @Test fun aSamePackageTypeCanOccupyAQualifiedConstructorPrefix() {
        subscriberPeer("demo", "demo", "import net.minecraft.world.item.Item; public class demo { $discardedConstructor }")
        rejects(listShape().replace("new Ours(props())", "new demo.Ours(props())"))
    }

    @Test fun aNonSelectedNestedItemDoesNotBlockAnUnrelatedRegistration() {
        val text = constructorMember(listShape("List.of(TWO)"))
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 2, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        assertTrue("new Ours(props())" in source.readText())
        assertTrue("stacksTo(1).tab(CreativeModeTab.TAB_TOOLS)" in source.readText())
    }

    @Test fun aRecipeCertificateAlsoChecksTheQualifiedConstructorRoot() {
        val parser = com.github.javaparser.JavaParser()
        val registry = parser.parse("""
            package demo;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            class Catalog {
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                static final RegistryObject<Item> PAPER = ITEMS.register("paper",
                    () -> new demo.Ours(new Item.Properties().tab(CreativeModeTab.TAB_MATERIALS)));
            }
        """.trimIndent()).result.orElseThrow()
        val item = parser.parse("package demo; import net.minecraft.world.item.Item; " +
            "class Ours extends Item { Ours(Properties p) { super(p); } }").result.orElseThrow()
        val mask = parser.parse("package demo; import net.minecraft.world.item.Item; " +
            "class demo { $discardedConstructor }").result.orElseThrow()
        val units = listOf(registry, item)
        val names = setOf("PAPER")
        assertEquals(mapOf("PAPER" to "paper"),
            Forge1192CreativeTabMembership.nativeResults(units, registry, names, "\"demo\""))
        assertEquals(null, Forge1192CreativeTabMembership.nativeResults(units + mask, registry, names, "\"demo\""))
    }

    private fun variableConstructor(
        text: String = listShape(),
        primary: String = "Object... notes",
        alternative: String? = "String title, Object... rest",
        arguments: String = "\"title\"",
        parent: Boolean = false
    ): String {
        val owner = if (parent) "Earlier" else "Ours"
        val extra = if (alternative == null) "" else
            "\n    $owner(Properties ignored, $alternative) { super(new Item.Properties()); }"
        val constructors = "$owner(Properties init, $primary) { super(init.durability(32)); }$extra"
        if (parent) {
            return text.replace("class Ours extends Item", "class Ours extends Earlier")
                .replace("super(init.durability(32));", "super(init, $arguments);") +
                "\nclass Earlier extends Item {\n    $constructors\n}"
        }
        return text.replace("new Ours(props())", "new Ours(props(), $arguments)")
            .replace("Ours(Properties init) { super(init.durability(32)); }", constructors)
    }

    private fun rejectsCompetingConstructor(text: String, owner: String = "Ours") {
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertEquals(listOf("Competing variable-arity item constructor for demo.$owner"), dry.errors)
        assertTrue(dry.changes.isEmpty())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        assertEquals(text, source.readText())
    }

    private fun acceptsConstructor(text: String, call: String, retained: String) {
        setup(text)
        val dry = Forge1192CreativeTabMembership.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.changes.size == 3, dry.toString())
        assertEquals(text, source.readText())
        assertEquals(dry, Forge1192CreativeTabMembership.apply(project))
        val actual = source.readText()
        assertTrue(call in actual && retained in actual, actual)
        assertTrue("BuildCreativeModeTabContentsEvent" !in actual && "event.accept(" !in actual, actual)
    }

    @Test fun anEmptyVarargsTailCanSelectAnotherConstructor() =
        rejectsCompetingConstructor(variableConstructor())

    @Test fun aDirectMemberAlsoNeedsAUniqueConstructor() =
        rejectsCompetingConstructor(variableConstructor(listShape().replace(
            "for (RegistryObject<Item> item : MEMBERS) { event.accept(item); }", "event.accept(ONE);")))

    @Test fun aVariableTailIsNotExcludedByAnInapplicableExactFormalCount() =
        rejectsCompetingConstructor(variableConstructor(primary = "long index"))

    @Test fun aCompetingVariableTailAtTheParentAlsoBlocksTransfer() =
        rejectsCompetingConstructor(variableConstructor(parent = true), "Earlier")

    @Test fun aShorterVarargsSignatureCanConsumeMultipleArguments() =
        rejectsCompetingConstructor(variableConstructor(primary = "long index, long scale",
            alternative = "String... labels", arguments = "\"title\", \"description\""))

    @Test fun aVariableArityConflictInAQualifiedGroupIsNotIgnored() =
        rejectsCompetingConstructor(variableConstructor(listLoop("Collection.MEMBERS")))

    @Test fun aSameLengthOverloadRemainsUnproved() =
        rejects(variableConstructor(alternative = "String... labels"))

    @Test fun anOnlyVarargsConstructorRetainsItsForwardingProof() =
        acceptsConstructor(variableConstructor(alternative = null),
            "new Ours(props().tab(CreativeModeTab.TAB_TOOLS), \"title\")", "super(init.durability(32));")

    @Test fun aLargerRequiredPrefixCannotConsumeThisRegistration() =
        acceptsConstructor(variableConstructor(alternative = "String title, String subtitle, Object... rest"),
            "new Ours(props().tab(CreativeModeTab.TAB_TOOLS), \"title\")", "super(new Item.Properties());")

    @Test fun aLargerRequiredPrefixCannotConsumeThisParentInvocation() =
        acceptsConstructor(variableConstructor(alternative = "String title, String subtitle, Object... rest", parent = true),
            "super(init, \"title\");", "new Ours(props().tab(CreativeModeTab.TAB_TOOLS))")

    @Test fun aNonVarargsConstructorOfAnotherLengthDoesNotCompete() =
        acceptsConstructor(variableConstructor(alternative = "String title, String subtitle"),
            "new Ours(props().tab(CreativeModeTab.TAB_TOOLS), \"title\")", "super(new Item.Properties());")

    @Test fun aDifferentOwnerWithVarargsDoesNotBlockThisMember() {
        val peer = "class Peer extends Item { Peer(Properties p, Object... args) { super(new Item.Properties()); } }"
        acceptsTabPeer(listShape() + "\n" + peer, peer)
    }

    private fun qualifiedList(factory: String = "java.util.List.of(ONE, TWO)") =
        listShape(factory).replace("import java.util.List;\n", "")
            .replace("static final List<", "static final java.util.List<")

    @Test fun theFullyQualifiedListNeedsNoImportAndKeepsItsInitializer() {
        val text = qualifiedList()
        val direct = text.replace("for (RegistryObject<Item> item : MEMBERS) { event.accept(item); }",
            "event.accept(ONE); event.accept(TWO);")
        val field = "private static final java.util.List<RegistryObject<Item>> MEMBERS = java.util.List.of(ONE, TWO);"
        acceptsTabPeer(direct, field)
        val expected = source.readText()
        acceptsTabPeer(text, field)
        assertEquals(expected, source.readText())
        assertTrue("import java.util.List;" !in expected && "stacksTo(1).tab(CreativeModeTab.TAB_TOOLS)" in expected)
    }

    @Test fun theDeclaredListCanBeQualifiedWithAnImportedFactory() =
        acceptsTabPeer(listShape().replace("static final List<", "static final java.util.List<"),
            "java.util.List<RegistryObject<Item>> MEMBERS = List.of(ONE, TWO);")

    @Test fun theQualifiedFactoryCanProduceAnImportedFieldType() =
        acceptsTabPeer(listShape("java.util.List.of(ONE, TWO)"), "MEMBERS = java.util.List.of(ONE, TWO);")

    @Test fun theQualifiedListStillAcceptsAGroupedStaticFieldRead() =
        acceptsTabPeer(qualifiedList().replace("item : MEMBERS", "item : (Collection.MEMBERS)"),
            "java.util.List.of(ONE, TWO)")

    @Test fun aPackageLikeFieldInAnotherTypeDoesNotOwnTheFactory() =
        acceptsTabPeer(qualifiedList() + "\nclass Other { static int java; }", "static int java;")

    @Test fun aValueNamedListDoesNotShadowAQualifiedFactoryExpression() =
        acceptsTabPeer(listDeclaration(listShape("java.util.List.of(ONE, TWO)"), "static int List;"), "static int List;")

    private val listPath =
        "\nclass OwnPath { final OwnPath util = this, List = this; " +
        "java.util.List<RegistryObject<Item>> of(RegistryObject<Item> a, RegistryObject<Item> b) " +
        "{ return java.util.List.of(b, a); } }"

    @Test fun aProjectFieldCanRebindAQualifiedFactoryExpression() =
        rejects(listDeclaration(listShape("java.util.List.of(ONE, TWO)"),
            "static final OwnPath java = new OwnPath();") + listPath)

    @Test fun aSubscriberMemberTypeCanOwnTheApparentPackage() =
        rejects(listDeclaration(listShape("java.util.List.of(ONE, TWO)"),
            "static class java { static final OwnPath util = new OwnPath(); }") + listPath)

    @Test fun aComputedQualifierCannotBeErasedFromTheFactoryProof() =
        rejects(listDeclaration(listShape("path().util.List.of(ONE, TWO)"),
            "static int reads; static OwnPath path() { reads++; return new OwnPath(); }") + listPath)

    @Test fun aSamePackageTypeCanHideThePackageAtAFullyQualifiedCall() {
        subscriberPeer("demo", "java", "class java { static final OwnPath util = new OwnPath(); }")
        rejects(listShape("java.util.List.of(ONE, TWO)") + listPath.replace("java.util.List", "List"))
    }

    @Test fun anImportCanBindTheFirstSegmentOfTheFactoryPath() =
        rejects(listShape("java.util.List.of(ONE, TWO)").replace("package demo;",
            "package demo;\nimport vendor.java;"))

    @Test fun aStarImportLeavesTheFirstSegmentUnproved() =
        rejects(qualifiedList().replace("package demo;", "package demo;\nimport vendor.*;"))

    @Test fun qualifiedListConstructionDoesNotRelaxEncounterOrder() =
        rejects(qualifiedList("java.util.List.of(TWO, ONE)"))

    @Test fun qualifiedListConstructionCannotEraseNullChecks() =
        rejects(qualifiedList("java.util.List.of(ONE, null)"))

    private fun secondUse(
        superCall: String,
        parentFormal: String = "",
        parentTail: String = "",
        leafTail: String = "",
        sourceText: String = listShape(),
        extra: String = "Other.held"
    ): String {
        val additional = "static final RegistryObject<Item> EXTRA = ITEMS.register(\"extra\", () -> new Item($extra));"
        val text = sourceText.replace("    static Item.Properties props()", "    $additional\n    static Item.Properties props()")
            .replace("class Ours extends Item", "class Ours extends Earlier")
            .replace("super(init.durability(32));", "super($superCall);$leafTail")
        return text + """
            |
            |class Earlier extends Item {
            |    Earlier(Item.Properties first$parentFormal) { super(first);$parentTail }
            |}
            |class Other {
            |    static final Item.Properties init = new Item.Properties();
            |    static Item.Properties held;
            |    static java.util.function.Supplier<Item.Properties> supplier;
            |    static int capture(Item.Properties extra) { held = extra; return 1; }
            |}
        """.trimMargin()
    }

    private fun trailingArgument(value: String, text: String = listShape()) =
        secondUse("init, $value", ", Item.Properties other", " Other.held = other;", sourceText = text)

    private fun trailingSupplier(value: String) =
        secondUse("init, $value", ", java.util.function.Supplier<Item.Properties> other",
            " Other.supplier = other;", extra = "Other.supplier.get()")

    private fun afterSuper(receiver: String) =
        secondUse("init", leafTail = " Other.supplier = $receiver::fireResistant;", extra = "Other.supplier.get()")

    private fun rejectsSecondUse(text: String) {
        rejects(text)
        val detail = Forge1192CreativeTabMembership.analyze(project)
        assertEquals(listOf("Item.Properties may escape its direct forwarding chain"), detail.errors)
    }

    @Test fun theDirectParentCannotReceiveTheTaggedObjectTwice() =
        rejectsSecondUse(trailingArgument("init"))

    @Test fun anUnrelatedFieldOfTheSameNameIsNotTheConstructorInput() {
        acceptsTabPeer(trailingArgument("Other.init"), "super(init, Other.init);")
        assertTrue("() -> new Item(Other.held)" in source.readText())
    }

    @Test fun theAliasCanBeGroupedInTheExtraParentArgument() =
        rejectsSecondUse(trailingArgument("((init))"))

    @Test fun qualifiedGroupsAlsoNeedOneForwardingPath() =
        rejectsSecondUse(trailingArgument("init", qualifiedList()))

    @Test fun theEarlierArrayProofCannotAllowAnEscapingParameter() =
        rejectsSecondUse(trailingArgument("init", observedShape))

    @Test fun aFluentArgumentCannotAlsoPublishItsReceiver() =
        rejectsSecondUse(secondUse("init.stacksTo(Other.capture(init))"))

    @Test fun aFluentArgumentCanReadADifferentObject() =
        acceptsTabPeer(secondUse("init.stacksTo(Other.capture(Other.init))"), "Other.capture(Other.init)")

    @Test fun aNestedSetterMustNotLeakTheTaggedReceiver() =
        rejectsSecondUse(secondUse("init.stacksTo(Other.capture(init)).fireResistant()"))

    @Test fun anExtraLambdaMayCaptureTheConstructorInput() =
        rejectsSecondUse(trailingSupplier("() -> init"))

    @Test fun anExtraLambdaMayReadAnIndependentQualifiedField() =
        acceptsTabPeer(trailingSupplier("() -> Other.init"), "() -> Other.init")

    @Test fun aBoundMethodReferenceInAnExtraArgumentCapturesItsReceiver() =
        rejectsSecondUse(trailingSupplier("init::fireResistant"))

    @Test fun aMethodReferenceInAnExtraArgumentCanBindADifferentReceiver() =
        acceptsTabPeer(trailingSupplier("Other.init::fireResistant"), "Other.init::fireResistant")

    @Test fun aBoundReferenceInTheRemainingBodyStillCapturesTheInput() =
        rejectsSecondUse(afterSuper("init"))

    @Test fun aReferenceToAnUnrelatedFieldCanRemainInTheBody() =
        acceptsTabPeer(afterSuper("Other.init"), "Other.init::fireResistant")

    @Test fun theExistingPostConstructionValueReadStillBlocksMigration() =
        rejects(secondUse("init", leafTail = " Other.held = init;"))

    @Test fun independentFluentReceiversKeepTheirEvaluationOrder() =
        acceptsTabPeer(secondUse("init.stacksTo(1), Other.init.fireResistant()",
            ", Item.Properties next", " Other.held = next;"), "super(init.stacksTo(1), Other.init.fireResistant());")

    @Test fun theInitializerCanUseItsExactDeclaringTypeForPriorStaticMembers() {
        val sourceText = listShape("List.of(Collection.ONE, Collection.TWO)")
        acceptsTabPeer(sourceText, "List.of(Collection.ONE, Collection.TWO)")
        val qualified = source.readText()
        acceptsTabPeer(listShape(), "List.of(ONE, TWO)")
        assertEquals(source.readText(), qualified.replace("List.of(Collection.ONE, Collection.TWO)", "List.of(ONE, TWO)"))
    }

    @Test fun groupedListArgumentsRemainInTheOriginalField() =
        acceptsTabPeer(listShape("List.of(((ONE)), (TWO))"), "List.of(((ONE)), (TWO))")

    @Test fun theFactoryAndAnArgumentCanBeQualifiedIndependently() =
        acceptsTabPeer(qualifiedList("java.util.List.of((Collection.ONE), TWO)"),
            "java.util.List.of((Collection.ONE), TWO)")

    @Test fun aSiblingFieldDoesNotShadowTheDeclaringClassOfTheGroup() =
        acceptsTabPeer(listShape("List.of(Collection.ONE, TWO)") + "\nclass Other { int Collection; }", "int Collection;")

    private val otherMember = "\nclass Other { final RegistryObject<Item> ONE; Other(RegistryObject<Item> one) { ONE = one; } }"

    @Test fun aValueWithTheSameNameCanSelectADifferentRegistration() =
        rejects(listDeclaration(listShape("List.of(Collection.ONE, TWO)"),
            "static final Other Collection = new Other(TWO);") + otherMember)

    @Test fun aPrimaryWithTheCorrectFieldNameIsNotATypeQualifier() =
        rejects(listDeclaration(listShape("List.of(select().ONE, TWO)"),
            "static int reads; static Other select() { reads++; return new Other(TWO); }") + otherMember)

    @Test fun aForeignStaticFieldDoesNotBelongToTheSubscriber() =
        rejects(listShape("List.of(Other.ONE, TWO)") +
            "\nclass Other { static final RegistryObject<Item> ONE = Collection.TWO; }")

    @Test fun declaringTypeQualificationDoesNotProveTheFieldWasInitialized() {
        val lines = listShape("List.of(Collection.ONE, Collection.TWO)").lines().toMutableList()
        val group = lines.single { " MEMBERS = " in it }
        lines.remove(group)
        lines.add(lines.indexOfFirst { " TWO = ITEMS." in it }, group)
        rejects(lines.joinToString("\n"))
    }

    @Test fun explicitQualifiedFieldsDoNotFixInvertedOrder() =
        rejects(listShape("List.of(Collection.TWO, Collection.ONE)"))

    @Test fun aQualifiedFieldAndItsSimpleSpellingAreOneRegistration() =
        rejects(listShape("List.of(Collection.ONE, ONE)"))

    @Test fun anAliasDoesNotBecomeARegistrationWhenQualified() =
        rejects(listDeclaration(listShape("List.of(Collection.ALIAS, TWO)"),
            "static final RegistryObject<Item> ALIAS = ONE;"))

    @Test fun groupingDoesNotProveANullListElement() =
        rejects(listShape("List.of((ONE), (null))"))

    @Test fun oneGroupedArrayArgumentIsNotOneScalarRegistration() =
        rejects(listDeclaration(listShape("List.of((Collection.ARRAY))"),
            "static final RegistryObject<Item>[] ARRAY = new RegistryObject[] { ONE, TWO };"))

    @Test fun explicitlySelectingTheElementTypeDoesNotProveAVarargsArray() =
        rejects(listDeclaration(listShape("List.<RegistryObject<Item>>of(Collection.ARRAY)"),
            "static final RegistryObject<Item>[] ARRAY = new RegistryObject[] { ONE, TWO };"))

    private val nestedBase =
        "static class Earlier extends Item { Earlier(Properties ignored) { super(new Item.Properties()); } }"

    private fun throughEarlier(text: String = listShape(), base: String = "demo.Earlier") =
        text.replace("class Ours extends Item", "class Ours extends $base") +
            "\nclass Earlier extends Item { Earlier(Properties p) { super(p); } }"

    @Test fun theParentTypeIsResolvedEvenWhenConstructionIsUnqualified() =
        rejects(throughEarlier(directMember("event.accept(ONE)")) + "\nclass demo { $nestedBase }")

    @Test fun listMembershipCannotUseAnUnrelatedConstructorWithTheSameSpelling() =
        rejects(throughEarlier() + "\nclass demo { $nestedBase }")

    @Test fun qualifyingARegistrationDoesNotProveItsSuperclass() =
        rejects(throughEarlier(listShape("List.of(Collection.ONE, TWO)")) + "\nclass demo { $nestedBase }")

    @Test fun followEveryParentEdgeNotJustTheFirstOne() =
        rejects(throughEarlier(base = "Intermediate") +
            "\nclass Intermediate extends demo.Earlier { Intermediate(Properties p) { super(p); } }" +
            "\nclass demo { $nestedBase }")

    @Test fun theHeaderOfASiblingIsNotInsideTheNestedOwner() =
        acceptsTabPeer(throughEarlier() + "\nclass Unrelated { static class demo { $nestedBase } }",
            "class Ours extends demo.Earlier")

    @Test fun theClassBodyDoesNotMaskItsOwnSuperclassQualifier() =
        acceptsTabPeer(throughEarlier().replace("extends demo.Earlier {",
            "extends demo.Earlier { static class demo { $nestedBase }"), "extends demo.Earlier")

    @Test fun aValueDoesNotRenameATypeInAnExtendsClause() =
        acceptsTabPeer(throughEarlier().replace("extends demo.Earlier {",
            "extends demo.Earlier { static Object demo;"), "static Object demo;")

    @Test fun aSamePackageMaskCanLiveInAnotherUnit() {
        subscriberPeer("demo", "demo", "import net.minecraft.world.item.Item; class demo { $nestedBase }")
        rejects(throughEarlier())
    }

    @Test fun aSameSimpleNameInAnotherPackageIsNotAVisibleType() {
        subscriberPeer("elsewhere", "demo", "import net.minecraft.world.item.Item; class demo { $nestedBase }")
        acceptsTabPeer(throughEarlier(), "class Ours extends demo.Earlier")
    }

    @Test fun aPeerCanSupplyABindingWitnessWithoutBeingEdited() {
        val witness = project.resolve("src/generated/java/demo/demo.java")
        val body = "package demo; import net.minecraft.world.item.Item; class demo { $nestedBase }"
        witness.parent.createDirectories()
        witness.writeText(body)
        rejects(throughEarlier())
        assertEquals(body, witness.readText())
    }

    @Test fun anUnrelatedGeneratedSimpleNameDoesNotChangeTheChosenType() {
        val witness = project.resolve("src/generated/java/elsewhere/demo.java")
        val body = "package elsewhere; import net.minecraft.world.item.Item; class demo { $nestedBase }"
        witness.parent.createDirectories()
        witness.writeText(body)
        acceptsTabPeer(throughEarlier(), "class Ours extends demo.Earlier")
        assertEquals(body, witness.readText())
    }

    @Test fun anImportedPrefixIsCheckedInTheUnitThatContainsTheHeader() {
        subscriberPeer("other", "demo", "import net.minecraft.world.item.Item; public class demo { " +
            "public static class Earlier extends Item { protected Earlier(Properties p) { super(new Item.Properties()); } } }")
        val child = throughEarlier().replace("import java.util.List;", "import java.util.List;\nimport other.demo;")
        rejects(child)
    }

    @Test fun aPackagePrefixIsIrrelevantForAnUnqualifiedLocalParent() =
        acceptsTabPeer(throughEarlier(base = "Earlier") + "\nclass demo { $nestedBase }", "class Ours extends Earlier")

    private val maskedContract = "class demo { interface TabHook { $tabContract } }"

    @Test fun aNestedDefaultCanHideBehindAPackageQualifiedInterface() =
        rejects(implementsTab("demo.TabHook", "interface TabHook {} $maskedContract"))

    @Test fun anInterfaceParentAlsoResolvesInItsOwnDeclaration() =
        rejects(implementsTab("Marker", "interface Marker extends demo.TabHook {} interface TabHook {} $maskedContract"))

    @Test fun aNestedInterfaceInAnUnrelatedBodyDoesNotBlockTheProvedContract() =
        acceptsTabPeer(implementsTab("demo.TabHook", "interface TabHook {} class Other { static $maskedContract }"),
            "implements demo.TabHook")

    @Test fun checkEachContractBeforeDeduplicatingItsSpelling() {
        subscriberPeer("other", "Leaf", "public interface Leaf extends demo.TabHook {}")
        subscriberPeer("other", "demo", "import net.minecraft.world.item.CreativeModeTab; $maskedContract")
        rejects(implementsTab("demo.TabHook, other.Leaf", "interface TabHook {}"))
    }

    @Test fun theRecipeResultProofCannotFollowAHiddenParent() {
        val parser = com.github.javaparser.JavaParser()
        val registry = parser.parse("""
            package demo;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            class Catalog {
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                static final RegistryObject<Item> PAPER = ITEMS.register("paper",
                    () -> new Ours(new Item.Properties().tab(CreativeModeTab.TAB_MATERIALS)));
            }
        """.trimIndent()).result.orElseThrow()
        val item = parser.parse("package demo; import net.minecraft.world.item.Item; " +
            "class Earlier extends Item { Earlier(Properties init) { super(init); } } " +
            "class Ours extends demo.Earlier { Ours(Properties init) { super(init); } }").result.orElseThrow()
        val mask = parser.parse("package demo; import net.minecraft.world.item.Item; " +
            "class demo { $nestedBase }").result.orElseThrow()
        val units = listOf(registry, item)
        val names = setOf("PAPER")
        assertEquals(mapOf("PAPER" to "paper"),
            Forge1192CreativeTabMembership.nativeResults(units, registry, names, "\"demo\""))
        val failure = kotlin.test.assertFailsWith<IllegalArgumentException> {
            Forge1192CreativeTabMembership.nativeResults(units + mask, registry, names, "\"demo\"")
        }
        assertEquals("Unproved item superclass owner for demo.Ours", failure.message)
    }
}

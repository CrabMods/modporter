package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgeItemColorSubscriptionsTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/orchard/swatches/OrchardArtifacts.java"
    private val subscriber = "src/main/java/orchard/swatches/SwatchSubscriptions.java"
    private val extra = "src/main/java/orchard/swatches/ExtraItemColorListener.java"
    private val custom = "src/main/java/orchard/swatches/OrchardAmulet.java"
    private val owned = """
        package orchard.swatches;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        @Mod("orchard_swatches")
        public final class OrchardArtifacts {
            private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "orchard_swatches");

            public static final RegistryObject<Item> GLOW_CHARM = ITEMS.register("glow_charm", () -> new Item(new Item.Properties()));
            public static final RegistryObject<Item> DUSK_CHARM = ITEMS.register("dusk_charm", () -> new Item(new Item.Properties().stacksTo(1)));

            public OrchardArtifacts() {
                ITEMS.register(FMLJavaModLoadingContext.get().getModEventBus());
            }
        }
    """.trimIndent() + "\n"
    private val old = """
        package orchard.swatches;

        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.ColorHandlerEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard_swatches", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
        public final class SwatchSubscriptions {
            @SubscribeEvent(receiveCanceled = true)
            public static void tintItems(ColorHandlerEvent.Item event) {
                event.getItemColors().register((stack, layer) -> layer == 0 ? 0x3D9272 : -1,
                    OrchardArtifacts.GLOW_CHARM.get(), OrchardArtifacts.DUSK_CHARM.get());
            }
        }
    """.trimIndent() + "\n"
    private val manual = """
        package orchard.swatches;

        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

        final class ExtraItemColorListener {
            static void attach() {
                FMLJavaModLoadingContext.get().getModEventBus().addListener(SwatchSubscriptions::tintItems);
            }
        }
    """.trimIndent() + "\n"
    private val customItem = """
        package orchard.swatches;

        import net.minecraft.world.item.Item;

        final class OrchardAmulet extends Item {
            OrchardAmulet(Item.Properties properties) { super(properties); }
        }
    """.trimIndent() + "\n"

    private val nested = old.replace("ColorHandlerEvent;", "ColorHandlerEvent.Item;")
        .replace("tintItems(ColorHandlerEvent.Item ", "tintItems(Item ")
        .replace(", OrchardArtifacts.DUSK_CHARM.get()", "")
    private val mixedOwner = owned.replace("new Item(new Item.Properties().stacksTo(1))",
        "new OrchardAmulet(new Item.Properties().stacksTo(1))")

    @Test
    fun ordinaryUsesThePublicRegisterDelegateForBothExistingOwnedItems() {
        val o = put(owner, owned)
        val s = put(subscriber, old)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(3, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(old, Files.readString(s))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(3, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(old), Files.readString(s))
        assertEquals(owned, Files.readString(o))
    }

    @Test
    fun directNestedItemImportKeepsItsSimpleCallbackParameterName() =
        positive(nested, owned, 2)

    @Test
    fun anUnselectedItemSupplierDoesNotHaveToConstructTheStockItem() {
        val f = put(custom, customItem)
        positive(nested, mixedOwner, 2)
        assertEquals(customItem, Files.readString(f))
    }

    @Test
    fun selectedAuthoredSubtypeDoesNotProveTheItemLikeIdentity() {
        val f = put(custom, customItem)
        hold(old, mixedOwner)
        assertEquals(customItem, Files.readString(f))
    }

    @Test
    fun argumentWrappedBeforeRegistrationIsNotADirectHolderRead() =
        hold(old.replace("OrchardArtifacts.DUSK_CHARM.get());",
            "java.util.Optional.of(OrchardArtifacts.DUSK_CHARM.get()).orElseThrow());"))

    @Test
    fun repeatsOfTheSameHolderAreNotAnIndependentItemList() =
        hold(old.replace("OrchardArtifacts.DUSK_CHARM.get()", "OrchardArtifacts.GLOW_CHARM.get()"))

    @Test
    fun aSeparateManualModBusReferenceHoldsTheWholeSubscriber() {
        val f = put(extra, manual)
        hold(old)
        assertEquals(manual, Files.readString(f))
    }

    @Test
    fun generatedTargetOuterDoesNotBindTheStockDelegate() {
        val source = "package net.minecraftforge.client.event;\npublic class RegisterColorHandlersEvent { public static final class Item {} }\n"
        val f = put("src/generated/java/net/minecraftforge/client/event/RegisterColorHandlersEvent.java", source)
        hold(old)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun differentRegisteredNamespaceCannotAuthorizeThisColorBinding() =
        hold(old.replace("modid = \"orchard_swatches\"", "modid = \"other_swatches\""))

    @Test
    fun existingUnprovedDeliveryMetadataIsNotChanged() =
        hold(old.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun itemColorsCallbackOnTheWrongPhysicalSideStaysUnchanged() =
        hold(old.replace("value = Dist.CLIENT", "value = Dist.DEDICATED_SERVER"))

    @Test
    fun retainingTheEventInsideTheColorFunctionDoesNotProveTheStockPath() =
        hold(old.replace("layer == 0 ? 0x3D9272 : -1", "event.getBlockColors() == null ? -1 : 0x3D9272"))

    @Test
    fun aSiblingBlockCallbackUnderTheSameOuterImportIsNotSplit() =
        hold(old.replace("    @SubscribeEvent(receiveCanceled = true)",
            "    @SubscribeEvent(receiveCanceled = true)\n" +
                "    public static void tintBlocks(ColorHandlerEvent.Block event) {}\n\n" +
                "    @SubscribeEvent(receiveCanceled = true)"))

    @Test
    fun duplicateLiteralHolderKeysCannotProveAClosedRegistry() =
        hold(old, owned.replace("\"dusk_charm\"", "\"glow_charm\""))

    @Test
    fun anUnrelatedColorHandlerWithTheSameLeafNameIsNotAForgeCandidate() {
        val text = old.replace("net.minecraftforge.client.event.ColorHandlerEvent", "orchard.foreign.ColorHandlerEvent")
        val s = put(subscriber, text)
        put(owner, owned)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(s))
    }

    @Test
    fun selectorLeavesTypedColorProfilesAndEarlierForgeSourceAlone() {
        assertNotNull(ForgeItemColorSubscriptions.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeItemColorSubscriptions.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeItemColorSubscriptions.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun positive(source: String, itemSource: String, count: Int) {
        val s = put(subscriber, source)
        val o = put(owner, itemSource)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(count, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(source, Files.readString(s))
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(source), Files.readString(s))
        assertEquals(itemSource, Files.readString(o))
    }

    private fun after(source: String) = source.replace("ColorHandlerEvent", "RegisterColorHandlersEvent")
        .replace("event.getItemColors().register(", "event.register(")

    private fun hold(source: String, itemSource: String = owned) {
        val s = put(subscriber, source)
        val o = put(owner, itemSource)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$subscriber: unproved client MOD item color subscription; event left unchanged"), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(source, Files.readString(s))
        assertEquals(itemSource, Files.readString(o))
    }

    private fun pass() = assertNotNull(ForgeItemColorSubscriptions.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

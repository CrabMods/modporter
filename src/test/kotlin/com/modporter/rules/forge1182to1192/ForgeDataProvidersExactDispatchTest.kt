package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ForgeDataProvidersExactDispatchTest {
    @TempDir lateinit var project: Path

    @Test fun directAndUnguardedAliasDoNotGetAProvablyDifferentVirtualCall() {
        val original = fixture("""
            event.getGenerator().addProvider(provider);
            DataGenerator alias = event.getGenerator();
            alias.addProvider(provider);
        """.trimIndent())
        val before = original.readText()
        val result = ForgeDataProviders().apply(project)
        assertEquals(0, result.changeCount)
        assertEquals(before, original.readText())
        assertEquals(2, result.skipped.size)
    }

    @Test fun existingExactThenEntryCanRetainNativeDispatch() {
        val source = fixture("""
            DataGenerator alias = event.getGenerator();
            if (alias.getClass() == DataGenerator.class) {
                alias.addProvider(provider);
            }
        """.trimIndent())
        val result = ForgeDataProviders().apply(project)
        assertEquals(1, result.changeCount)
        assertTrue(result.skipped.isEmpty())
        assertTrue(source.readText().contains("if (alias.getClass() == DataGenerator.class)"))
        assertTrue(source.readText().contains("alias.addProvider(true, provider);"))
    }

    @Test fun testingDifferentAliasOrUsingElseDoesNotProveTheReceiver() {
        val source = fixture("""
            DataGenerator first = event.getGenerator();
            DataGenerator other = event.getGenerator();
            if (other.getClass() == DataGenerator.class) first.addProvider(provider);
            if (first.getClass() == DataGenerator.class) {} else first.addProvider(provider);
        """.trimIndent())
        val before = source.readText()
        val result = ForgeDataProviders().apply(project)
        assertEquals(0,result.changeCount)
        assertEquals(before,source.readText())
        assertEquals(2,result.skipped.size)
    }

    private val catalog = """
        package orchard;

        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.DataProvider;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class DataCatalog {
            static DataProvider catalog;

            @SubscribeEvent
            public static void gather(GatherDataEvent event) {
                DataGenerator generator = event.getGenerator();
                if (generator.getClass() != DataGenerator.class) return;
                if (catalog != null) generator.addProvider(catalog);
            }
        }
    """.trimIndent() + "\n"

    private val confirmed = catalog.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)")

    private fun file(text: String): Path =
        project.resolve("src/main/java/orchard").createDirectories().resolve("DataCatalog.java").also {
            it.writeText(text)
        }

    private fun hold(text: String, delivery: Boolean = true) {
        val path = file(text)
        val event = ForgeEventAccessors()
        val provider = ForgeDataProviders()
        val first = event.analyze(project)
        val second = provider.analyze(project)
        assertEquals(text, path.readText())
        assertEquals(first, event.apply(project))
        assertEquals(second, provider.apply(project))
        for (result in listOf(first, second)) {
            assertEquals(0, result.errorCount)
            assertEquals(0, result.changeCount)
            assertEquals(1, result.skipped.size, text)
        }
        if (delivery) {
            val prefix = "src/main/java/orchard/DataCatalog.java: unverified canceled-event delivery for GatherDataEvent; "
            assertEquals(prefix + "event import unchanged", first.skipped.single())
            assertEquals(prefix + "alias scheduling unchanged", second.skipped.single())
        }
        assertEquals(text, path.readText())
    }

    @Test fun deliveryMustAlreadyBeUnconditionalBeforeScheduling() {
        for (annotation in listOf("@SubscribeEvent", "", "@SubscribeEvent()", "@SubscribeEvent(receiveCanceled = false)",
            "@SubscribeEvent(receiveCanceled = !false)",
            "@SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOW, receiveCanceled = true)")) {
            hold(catalog.replace("@SubscribeEvent", annotation))
        }
    }

    @Test fun aConfirmedModSubscriberKeepsTheOriginalGeneratorGuardAndFlag() {
        val path = file(confirmed)
        val event = ForgeEventAccessors()
        val provider = ForgeDataProviders()
        val first = event.analyze(project)
        val second = provider.analyze(project)
        assertEquals(confirmed, path.readText())
        assertEquals(first, event.apply(project))
        assertEquals(second, provider.apply(project))
        assertEquals(listOf("forge-native-event-type"), first.changes.map { it.ruleId })
        assertEquals(listOf("forge-data-provider-enabled"), second.changes.map { it.ruleId })
        assertTrue(first.skipped.isEmpty() && second.skipped.isEmpty())
        assertEquals(confirmed.replace("forge.event.lifecycle.GatherDataEvent", "data.event.GatherDataEvent")
            .replace("addProvider(catalog)", "addProvider(true, catalog)"), path.readText())
        assertEquals(0, event.apply(project).changeCount + provider.apply(project).changeCount)
    }

    @Test fun oneUnverifiedMethodHoldsTheSharedImportAndAllItsAliases() {
        val another = catalog.substringAfter("static DataProvider catalog;").substringBeforeLast("}")
            .replace("void gather(", "void gatherMore(")
        hold(confirmed.substringBeforeLast("}") + another + "}\n")
    }

    @Test fun aFlagOnADifferentOwnerOrBusDoesNotAuthorizeChanges() {
        hold(confirmed.replace("Mod.EventBusSubscriber.Bus.MOD", "Mod.EventBusSubscriber.Bus.FORGE"))
        hold(confirmed.replace("net.minecraftforge.eventbus.api.SubscribeEvent", "other.SubscribeEvent"))
        hold(confirmed.replace("class DataCatalog", "class DataCatalog extends Parent"), delivery = false)
        val declaration = project.resolve("src/generated/java/other").createDirectories().resolve("Owner.java")
        for (name in listOf("net.minecraftforge.eventbus.api.SubscribeEvent", "net.minecraftforge.fml.common.Mod",
            "net.minecraftforge.eventbus.api.Event", "net.minecraftforge.fml.event.IModBusEvent")) {
            declaration.writeText("package " + name.substringBeforeLast('.') + "; class " + name.substringAfterLast('.') + " {}")
            hold(confirmed)
        }
    }

    @Test fun aTrueFlagCannotProveEventStateOrConsumerDelivery() {
        hold(confirmed.replace("DataGenerator generator =", "if (event.isCancelable()) return; DataGenerator generator ="))
        hold(confirmed.replace("static DataProvider catalog;",
            "static DataProvider catalog; static java.util.function.Consumer<GatherDataEvent> ref = DataCatalog::gather;"),
            delivery = false)
        hold(confirmed.replace("static DataProvider catalog;",
            "static DataProvider catalog; static void remember(Object e) {}")
            .replace("DataGenerator generator =", "remember(event); DataGenerator generator ="))
    }

    @Test fun aSecondConsumerInAnotherUnitHoldsBothPasses() {
        val source = """
            package orchard;

            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

            @Mod("orchard")
            public final class OrchardMod {
                public OrchardMod() {
                    FMLJavaModLoadingContext.get().getModEventBus().addListener(DataCatalog::gather);
                }
            }
        """.trimIndent() + "\n"
        val path = project.resolve("src/main/java/orchard").createDirectories().resolve("OrchardMod.java")
        path.writeText(source)
        hold(confirmed)
        assertEquals(source, path.readText())
    }

    @Test fun aGeneratedLambdaCanForwardTheOriginalEvent() {
        val source = """
            package wiring;
            import static orchard.DataCatalog.gather;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            public class Scheduled {
                public static void install(IEventBus bus) {
                    bus.addListener((GatherDataEvent event) -> gather(event));
                }
            }
        """.trimIndent() + "\n"
        val path = project.resolve("src/generated/java/wiring").createDirectories().resolve("Scheduled.java")
        path.writeText(source)
        hold(confirmed)
        assertEquals(source, path.readText())
    }

    @Test fun aForwardingConsumerInTheSameUnitHoldsSchedulingToo() {
        val method = """
            static void install(net.minecraftforge.eventbus.api.IEventBus bus) {
                bus.addListener((GatherDataEvent argument) -> DataCatalog.gather(argument));
            }
        """.trimIndent()
        // The extra type use already prevents the event import edit. The alias
        // pass must independently identify the call rather than editing alone.
        val text = confirmed.substringBeforeLast("}") + method + "\n}\n"
        hold(text, delivery = false)
        assertEquals("src/main/java/orchard/DataCatalog.java: unverified canceled-event delivery for GatherDataEvent; alias scheduling unchanged",
            ForgeDataProviders().analyze(project).skipped.single())
    }

    @Test fun noArgumentCallsAndLiteralNullCannotForwardACanceledEvent() {
        val source = """
            package orchard;
            class Notes {
                static void gather() {}
                static void caller() { gather(); DataCatalog.gather(null); }
            }
        """.trimIndent() + "\n"
        val notes = project.resolve("src/main/java/orchard").createDirectories().resolve("Notes.java")
        notes.writeText(source)
        val path = file(confirmed)
        val first = ForgeEventAccessors().apply(project)
        val second = ForgeDataProviders().apply(project)
        assertEquals(1, first.changeCount)
        assertEquals(1, second.changeCount)
        assertEquals(0, first.errorCount + second.errorCount)
        assertTrue(first.skipped.isEmpty() && second.skipped.isEmpty())
        assertEquals(confirmed.replace("forge.event.lifecycle.GatherDataEvent", "data.event.GatherDataEvent")
            .replace("addProvider(catalog)", "addProvider(true, catalog)"), path.readText())
        assertEquals(source, notes.readText())
    }

    @Test fun alreadyNativeEventImportDoesNotReclassifyExistingScheduling() {
        val source = catalog.replace("forge.event.lifecycle.GatherDataEvent", "data.event.GatherDataEvent")
        val path = file(source)
        val event = ForgeEventAccessors().apply(project)
        assertTrue(event.changes.isEmpty() && event.skipped.isEmpty())
        val provider = ForgeDataProviders().apply(project)
        assertEquals(1, provider.changeCount)
        assertTrue(provider.skipped.isEmpty())
        assertEquals(source.replace("addProvider(catalog)", "addProvider(true, catalog)"), path.readText())
    }

    private fun fixture(body: String): Path {
        val src = project.resolve("src/main/java").createDirectories().resolve("StockDatagen.java")
        src.writeText("""
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            final class StockDatagen {
                static void add(GatherDataEvent event, DataProvider provider) {
                    $body
                }
            }
        """.trimIndent())
        return src
    }
}

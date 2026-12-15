package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeDataProviderNameTimingTest {
    @TempDir lateinit var project: Path

    private fun write(file: String, source: String) = project.resolve(file).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, source)
    }
    private val use = """
        package demo;
        import net.minecraft.data.DataGenerator;
        import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        @Mod.EventBusSubscriber(modid = "demo", bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class Registry {
            @SubscribeEvent(receiveCanceled = true)
            public static void schedule(GatherDataEvent event) {
                DataGenerator g = event.getGenerator();
                if (g.getClass() != DataGenerator.class) return;
                if (event.includeClient()) {
                    g.addProvider(/* do not lose */ new Words(g));
                    g.addProvider(new Plain(g));
                }
            }
        }
        final class Plain extends net.minecraftforge.common.data.LanguageProvider {
            Plain(net.minecraft.data.DataGenerator g) { super(g, "probe", "en_us"); }
            protected void addTranslations() { add("plain", "ok"); }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val base = """
        package demo;
        import net.minecraftforge.common.data.LanguageProvider;
        import net.minecraft.data.DataGenerator;
        class Words extends LanguageProvider {
            private int n;
            Words(DataGenerator g) { super(g, "probe", "ja_jp"); }
            @Override public String getName() { ++n; return "words"; }
            @Override protected void addTranslations() { add("count", String.valueOf(n)); }
        }
    """.trimIndent()

    private fun hold(source: String = use) {
        val path = write("src/main/java/demo/Registry.java", source)
        for (result in listOf(ForgeEventAccessors().analyze(project), ForgeEventAccessors().apply(project))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.single().contains("getName"))
        }
        for (result in listOf(ForgeDataProviders().analyze(project), ForgeDataProviders().apply(project))) {
            assertTrue(result.changes.isEmpty())
            assertEquals(2, result.skipped.size)
            assertTrue(result.skipped.all { it.contains("getName") })
        }
        assertEquals(source, Files.readString(path))
    }

    @Test fun mutableNameGetterFreezesAllCallsAndTheEventImport() {
        write("src/main/java/demo/Words.java", base)
        hold()
    }

    @Test fun generatedAncestorAndUnicodeCannotHideAnOverride() {
        val parent = base.replace("Words", "Parent").replace("getName", "getNam\\u0065")
        val file = write("src/generated/java/demo/Parent.java", parent)
        write("src/main/java/demo/Words.java", """
            package demo;
            class Words extends Parent { Words(net.minecraft.data.DataGenerator g) { super(g); } }
        """.trimIndent())
        hold()
        assertEquals(parent, Files.readString(file))
    }

    @Test fun anonymousGetterAndIndirectFactoryAreNotPure() {
        val overriding = "new Plain(g) { int n; public String getName() { return \"id\" + (++n); } }"
        hold(use.replace("final class Plain", "class Plain").replace("new Words(g)", overriding))
        write("src/main/java/demo/Words.java", base + "\nclass Factory { static Words make(DataGenerator g) { return new Words(g); } }")
        hold(use.replace("new Words(g)", "Factory.make(g)"))
    }

    @Test fun literalNameStillMaySynchronize() {
        write("src/main/java/demo/Words.java", base.replace("public String getName()", "public synchronized String getName()")
            .replace("++n; ", ""))
        hold()
    }

    @Test fun plainLiteralAndStockGetterKeepTheExactSchedule() {
        write("src/main/java/demo/Words.java", base.replace("++n; ", ""))
        val path = write("src/main/java/demo/Registry.java", use)
        val one = ForgeEventAccessors().apply(project)
        val two = ForgeDataProviders().apply(project)
        assertEquals(1, one.changes.size)
        assertEquals(2, two.changes.size)
        assertEquals(use.replace("net.minecraftforge.forge.event.lifecycle", "net.minecraftforge.data.event")
            .replace("new Words(g)", "true, new Words(g)").replace("new Plain(g)", "true, new Plain(g)"),
            Files.readString(path))
        assertTrue(ForgeDataProviders().apply(project).changes.isEmpty())
    }

    @Test fun independentFreshTypesAreNotBlockedByAnUnrelatedProvider() {
        write("src/main/java/demo/Words.java", base.replace("Words", "Unused"))
        write("src/main/java/demo/Carrier.java", """
            package demo;
            class Carrier { int n; String getName() { return String.valueOf(n++); } }
        """.trimIndent())
        val input = use.replace("new Words(g)", "new Plain(g)")
        val path = write("src/main/java/demo/Registry.java", input)
        val result = ForgeDataProviders().apply(project)
        assertTrue(result.skipped.isEmpty())
        assertEquals(2, result.changes.size)
        assertEquals(input.replace("new Plain(g)", "true, new Plain(g)"), Files.readString(path))
    }

    private val ignored = Character.toString(0x200d)

    @Test fun generatedGetterHasTheSameJavaName() {
        val source = base.replace("getName", "get" + ignored + "Name")
        val file = write("src/generated/java/demo/Words.java", source)
        hold()
        assertEquals(source, Files.readString(file))
    }

    @Test fun escapeCanAlsoSpellAnIgnoredCharacter() {
        write("src/main/java/demo/Words.java", base.replace("getName", "get\\u200dName"))
        hold()
    }

    @Test fun inheritanceAcrossDifferentSpellingsCanReachASuppliedProvider() {
        write("src/generated/java/demo/Meter.java", """
            package demo;
            class Meter implements java.security.Principal {
                int calls;
                public String getName() { ++calls; return "words"; }
            }
        """.trimIndent())
        write("src/main/java/demo/Words.java", """
            package demo;
            abstract class Words extends Meter implements net.minecraft.data.DataProvider {
                static Words supplied;
            }
        """.trimIndent().replace("extends Meter", "extends Me" + ignored + "ter"))
        hold(use.replace("new Words(g)", "Words.supplied"))
    }

    @Test fun anImportedRootCanHaveAnAlternateSpelling() {
        val source = base.replace("data.LanguageProvider;", "data.Lan" + ignored + "guageProvider;")
        write("src/main/java/demo/Words.java",
            source + "\nclass Factory { static Words make(DataGenerator g) { return new Words(g); } }")
        hold(use.replace("new Words(g)", "Factory.make(g)"))
    }

    @Test fun anonymousEffectFreezesItsConcreteCompanion() {
        val task = "new Plain(g) { int n; public String get" + ignored + "Name() { return \"id\" + (++n); } }"
        hold(use.replace("final class Plain", "class Plain").replace("new Words(g)", task))
    }

    @Test fun aDifferentSpellingCannotGiveAnExemptionForAFreshObject() {
        write("src/main/java/demo/Words.java", base)
        hold(use.replace("new Words(g)", "new Pl" + ignored + "ain(g)"))
    }

    @Test fun alternateSelectorCannotLeaveTheCompanionHalfConverted() {
        write("src/main/java/demo/Words.java", base)
        val source = use.replaceFirst("g.addProvider", "g.addPro" + ignored + "vider")
        val path = write("src/main/java/demo/Registry.java", source)
        for (result in listOf(ForgeEventAccessors().apply(project), ForgeDataProviders().apply(project))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.single().contains("getName"))
        }
        assertEquals(source, Files.readString(path))
    }

    @Test fun aLiteralGetterIsStillPureWithEitherSpelling() {
        val source = base.replace("++n; ", "").replace("getName", "get" + ignored + "Name")
        write("src/main/java/demo/Words.java", source)
        val path = write("src/main/java/demo/Registry.java", use)
        val event = ForgeEventAccessors().apply(project)
        val providers = ForgeDataProviders().apply(project)
        assertTrue(event.skipped.isEmpty() && providers.skipped.isEmpty())
        assertEquals(1, event.changes.size)
        assertEquals(2, providers.changes.size)
        assertEquals(use.replace("net.minecraftforge.forge.event.lifecycle", "net.minecraftforge.data.event")
            .replace("new Words(g)", "true, new Words(g)").replace("new Plain(g)", "true, new Plain(g)"),
            Files.readString(path))
    }

    private val constants = """
        package demo;
        enum Words implements net.minecraft.data.DataProvider {
            FIRST,
            SECOND { @Override public String getName() { ++calls; return "second"; } };
            static int calls;
            @Override public String getName() { return "first"; }
            @Override public void run(net.minecraft.data.HashCache output) {}
        }
    """.trimIndent()

    @Test fun aConstantCanOverrideTheOrdinaryLiteralGetter() {
        val path = write("src/main/java/demo/Words.java", constants)
        hold(use.replace("new Words(g)", "Words.SECOND"))
        assertEquals(constants, Files.readString(path))
    }

    @Test fun generatedEnumCanInheritTheProviderContractAndEscapeThroughAFactory() {
        val source = constants.replace("implements net.minecraft.data.DataProvider", "implements Named")
            .replaceFirst("getName()", "get" + ignored + "Name()")
        write("src/generated/java/demo/Words.java", source)
        write("src/main/java/demo/Named.java", """
            package demo;
            interface Named extends net.minecraft.data.DataProvider {
                static Named create() { return Words.SECOND; }
            }
        """.trimIndent())
        hold(use.replace("new Words(g)", "Named.create()"))
    }

    @Test fun literalOverridesStillKeepTheGroupEligible() {
        val source = constants.replace("++calls; ", "")
        write("src/main/java/demo/Words.java", source)
        val input = use.replace("new Words(g)", "Words.SECOND")
        val path = write("src/main/java/demo/Registry.java", input)
        val event = ForgeEventAccessors().apply(project)
        val providers = ForgeDataProviders().apply(project)
        assertTrue(event.skipped.isEmpty() && providers.skipped.isEmpty())
        assertEquals(1, event.changes.size)
        assertEquals(2, providers.changes.size)
        assertEquals(input.replace("net.minecraftforge.forge.event.lifecycle", "net.minecraftforge.data.event")
            .replace("Words.SECOND", "true, Words.SECOND").replace("new Plain(g)", "true, new Plain(g)"),
            Files.readString(path))
    }

    @Test fun unrelatedEnumDoesNotMakeAProviderFactoryObservable() {
        write("src/main/java/demo/Signs.java", """
            package demo;
            enum Signs implements java.security.Principal {
                NORTH { public String getName() { return "north" + (++calls); } };
                static int calls;
            }
        """.trimIndent())
        val input = use.replace("new Words(g)", "source(g)")
            .replace("    @SubscribeEvent", "    static Plain source(DataGenerator g) { return new Plain(g); }\n    @SubscribeEvent")
        val path = write("src/main/java/demo/Registry.java", input)
        val providers = ForgeDataProviders().apply(project)
        assertTrue(providers.skipped.isEmpty())
        assertEquals(2, providers.changes.size)
        assertEquals(input.replace("source(g)", "true, source(g)").replace("new Plain(g));", "true, new Plain(g));"),
            Files.readString(path))
    }
}


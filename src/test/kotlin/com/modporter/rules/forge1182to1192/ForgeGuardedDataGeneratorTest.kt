package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeGuardedDataGeneratorTest {
    @TempDir lateinit var root: Path
    private val base = """
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.DataProvider;
        import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
        final class Registration {
            static void schedule(DataGenerator g, DataGenerator other, DataProvider first, DataProvider second, boolean enabled) {
                if (g.getClass() != DataGenerator.class) { return; }
                if (enabled) g.addProvider(/* keep */ first);
                g.addProvider(second);
            }
        }
    """.trimIndent()
    private fun write(s: String): Path {
        val p = root.resolve("src/main/java/Registration.java")
        Files.createDirectories(p.parent)
        return Files.writeString(p,s)
    }

    @Test fun theEarlyExitDominatesBothCallsWithoutChangingTheExistingCondition() {
        val file = write(base)
        val pass = ForgeDataProviders()
        val dry = pass.analyze(root)
        assertEquals(2,dry.changes.size)
        assertEquals(setOf("forge-data-provider-enabled"), pass.registeredRuleIds)
        assertEquals(listOf("forge-data-provider-enabled", "forge-data-provider-enabled"), dry.acceptedMatches)
        assertTrue(dry.skipped.isEmpty())
        assertEquals(base,Files.readString(file))
        val result = pass.apply(root)
        assertEquals(2,result.changes.size)
        assertEquals(dry.acceptedMatches, result.acceptedMatches)
        assertEquals(base.replace("/* keep */ first","/* keep */ true, first")
            .replace("addProvider(second)","addProvider(true, second)"), Files.readString(file))
        assertEquals(0,pass.apply(root).changes.size)
    }

    @Test fun aSiblingElseOrDifferentRuntimeObjectCannotProveTheDirectParameter() {
        val guard = "if (g.getClass() != DataGenerator.class) { return; }"
        for (change in listOf(
            "", "if (other.getClass() != DataGenerator.class) return;",
            "if (g.getClass() == DataGenerator.class) return;",
            "if (g.getClass() != DataGenerator.class) { if(enabled) return; }",
            "if (enabled) { if (g.getClass() != DataGenerator.class) return; }",
            "if (g.getClass() == DataGenerator.class) {}",
            "if (g.getClass() != DataGenerator.class) return; g = other;",
            "if (g.getClass() != DataGenerator.class) return; if (enabled) (g) = other;"
        )) {
            val input = base.replace(guard,change)
            val p = write(input)
            val result = ForgeDataProviders().apply(root)
            assertEquals(0,result.changes.size,change)
            assertEquals(2,result.skipped.size,change)
            assertEquals(input,Files.readString(p))
        }
    }

    @Test fun sameSpellingBeforeAliasDeclarationMayOnlyGuardAField() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            final class Registration {
                DataGenerator g;
                void schedule(GatherDataEvent event, DataProvider provider) {
                    if (g.getClass()!=DataGenerator.class) return;
                    DataGenerator g = event.getGenerator();
                    g.addProvider(provider);
                }
            }
        """.trimIndent()
        val file = write(input)
        val result = ForgeDataProviders().apply(root)
        assertEquals(0,result.changes.size)
        assertEquals(1,result.skipped.size)
        assertEquals(input,Files.readString(file))
    }

    @Test fun authoredGeneratorCannotSelfCertifyThroughTheRuntimeClassGuard() {
        val source = write(base)
        val p = root.resolve("src/generated/java/unrelated/Filename.java")
        Files.createDirectories(p.parent)
        for (extra in listOf("package net.minecraft.data; class DataGenerator {}",
            "package net.minecraft.data; class DataGen\\u0065rator {}",
            "package net.minecraft.data; class Broken {")) {
            Files.writeString(p,extra)
            val result = ForgeDataProviders().apply(root)
            assertTrue(result.changes.isEmpty(),extra)
            assertEquals(2,result.skipped.size,extra)
            assertTrue(result.skipped.all { "not proved stock" in it })
            assertEquals(base,Files.readString(source))
        }
    }

    @Test fun groupedEarlyExitKeepsOriginalTriviaAndBothCalls() {
        val input = base.replace("g.getClass() != DataGenerator.class",
            "(/* exact */ (g.getClass() != DataGenerator.class))").replace("\n", "\r\n")
        val path = write(input)
        val pass = ForgeDataProviders()
        val dry = pass.analyze(root)
        assertEquals(listOf("forge-data-provider-enabled", "forge-data-provider-enabled"), dry.acceptedMatches)
        assertEquals(input, Files.readString(path))
        assertEquals(dry, pass.apply(root))
        assertEquals(input.replace("/* keep */ first", "/* keep */ true, first")
            .replace("addProvider(second)", "addProvider(true, second)"), Files.readString(path))
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test fun groupedEqualityOnlyProvesTheTrueArm() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            final class Registration {
                static void add(DataGenerator g, DataProvider yes, DataProvider no) {
                    if ((g.getClass() == DataGenerator.class)) g.addProvider(yes);
                    else g.addProvider(no);
                }
            }
        """.trimIndent()
        val path = write(input)
        val result = ForgeDataProviders().apply(root)
        assertEquals(listOf("forge-data-provider-enabled"), result.acceptedMatches)
        assertEquals(1, result.skipped.size)
        assertEquals(input.replace("addProvider(yes)", "addProvider(true, yes)"), Files.readString(path))
    }

    @Test fun groupingCannotFixADifferentReceiverOrBroadenTheCondition() {
        for (condition in listOf(
            "other.getClass() != DataGenerator.class",
            "g.getClass() == DataGenerator.class",
            "g.getClass() != DataGenerator.class && enabled",
            "(g.getClass()) != DataGenerator.class",
            "g.getClass() != (DataGenerator.class)"
        )) {
            val input = base.replace("g.getClass() != DataGenerator.class", "($condition)")
            val path = write(input)
            val result = ForgeDataProviders().apply(root)
            assertTrue(result.changes.isEmpty(), condition)
            assertEquals(2, result.skipped.size, condition)
            assertEquals(input, Files.readString(path))
        }
    }

    @Test fun groupedGuardDoesNotBypassNameTimingOrReleaseTheEventImport() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraftforge.common.data.LanguageProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            final class Registration {
                static void schedule(GatherDataEvent event) {
                    DataGenerator g = event.getGenerator();
                    if ((g.getClass() != DataGenerator.class)) return;
                    if (event.includeClient()) g.addProvider(new Words(g));
                }
            }
            final class Words extends LanguageProvider {
                private int reads;
                Words(DataGenerator g) { super(g, "sample", "fr_fr"); }
                @Override public String getName() { reads++; return "words"; }
                @Override protected void addTranslations() { add("sample.count", String.valueOf(reads)); }
            }
        """.trimIndent()
        val path = write(input)
        for (result in listOf(ForgeEventAccessors().apply(root), ForgeDataProviders().apply(root))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.single().contains("getName"))
        }
        assertEquals(input, Files.readString(path))
    }

    @Test fun inequalityElseKeepsBothProviderSitesAndTheNonStockBranch() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            final class Registration {
                static int extensions;
                static void add(DataGenerator g, DataProvider recipes, DataProvider text, boolean client) {
                    if ((g.getClass() != DataGenerator.class)) {
                        ++extensions;
                    } else {
                        g.addProvider(recipes);
                        if (client) g.addProvider(/* locale */ text);
                    }
                }
            }
        """.trimIndent().replace("\n", "\r\n")
        val path = write(input)
        val pass = ForgeDataProviders()
        val preview = pass.analyze(root)
        assertEquals(List(2) { "forge-data-provider-enabled" }, preview.acceptedMatches)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(input, Files.readString(path))
        assertEquals(preview, pass.apply(root))
        val expected = input.replace("addProvider(recipes)", "addProvider(true, recipes)")
            .replace("/* locale */ text", "/* locale */ true, text")
        assertEquals(expected, Files.readString(path))
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(expected, Files.readString(path))
    }

    @Test fun inequalityOnlyProvesItsElseArm() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            final class Registration {
                static void add(DataGenerator g, DataProvider extension, DataProvider stock) {
                    if (g.getClass() != DataGenerator.class) g.addProvider(extension);
                    else g.addProvider(stock);
                }
            }
        """.trimIndent()
        val path = write(input)
        val result = ForgeDataProviders().apply(root)
        assertEquals(listOf("forge-data-provider-enabled"), result.acceptedMatches)
        assertTrue(result.skipped.single().contains("open DataGenerator parameter"))
        assertEquals(input.replace("addProvider(stock)", "addProvider(true, stock)"), Files.readString(path))
    }

    @Test fun inequalityElseDoesNotAuthorizeAnotherReceiverWriteOrExecution() {
        for (body in listOf(
            "if (other.getClass() != DataGenerator.class) {} else g.addProvider(first);",
            "if (g.getClass() != DataGenerator.class && enabled) {} else g.addProvider(first);",
            "if (g.getClass() != DataGenerator.class) {} else { g = other; g.addProvider(first); }",
            "if (g.getClass() != DataGenerator.class) {} else {} g.addProvider(first);",
            "if (g.getClass() != DataGenerator.class) {} else { Runnable r = () -> g.addProvider(first); }"
        )) {
            val input = """
                import net.minecraft.data.DataGenerator;
                import net.minecraft.data.DataProvider;
                final class Registration {
                    static void add(DataGenerator g, DataGenerator other, DataProvider first, boolean enabled) {
                        $body
                    }
                }
            """.trimIndent()
            val path = write(input)
            val result = ForgeDataProviders().apply(root)
            assertTrue(result.changes.isEmpty(), body)
            assertEquals(emptyList<String>(), result.acceptedMatches, body)
            assertEquals(input, Files.readString(path))
        }
    }

    @Test fun inequalityElseDoesNotExpandEventAliases() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            final class Registration {
                static void add(GatherDataEvent event, DataProvider provider) {
                    DataGenerator g = event.getGenerator();
                    if (g.getClass() != DataGenerator.class) {} else g.addProvider(provider);
                }
            }
        """.trimIndent()
        val path = write(input)
        val result = ForgeDataProviders().apply(root)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.skipped.single().contains("open GatherDataEvent generator"))
        assertEquals(input, Files.readString(path))
    }

    @Test fun inequalityElsePreservesTheProviderNameTimingRefusal() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraftforge.common.data.LanguageProvider;
            final class Registration {
                static void add(DataGenerator g) {
                    if (g.getClass() != DataGenerator.class) {} else g.addProvider(new Labels(g));
                }
            }
            final class Labels extends LanguageProvider {
                private int reads;
                Labels(DataGenerator g) { super(g, "sample", "it_it"); }
                @Override public String getName() { reads++; return "labels"; }
                @Override protected void addTranslations() { add("sample.count", String.valueOf(reads)); }
            }
        """.trimIndent()
        val path = write(input)
        val result = ForgeDataProviders().apply(root)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.skipped.single().contains("getName"))
        assertEquals(input, Files.readString(path))
    }

    private fun guardedParameter(body: String) = """
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.DataProvider;
        final class Registration {
            static int extensions;
            static void schedule(DataGenerator g, DataGenerator other, DataProvider first, DataProvider second, boolean enabled) {
                $body
            }
        }
    """.trimIndent()

    @Test fun classLiteralFirstKeepsTheWrittenComparisonAndBothSites() {
        val input = guardedParameter("""
            if ((DataGenerator.class /* exact */ == g.getClass())) {
                if (enabled) g.addProvider(/* first */ first);
                g.addProvider(second);
            } else { extensions++; }
        """.trimIndent()).replace("\n", "\r\n")
        val path = write(input)
        val pass = ForgeDataProviders()
        val dry = pass.analyze(root)
        assertEquals(listOf("forge-data-provider-enabled", "forge-data-provider-enabled"), dry.acceptedMatches)
        assertTrue(dry.skipped.isEmpty())
        assertEquals(input, Files.readString(path))
        assertEquals(dry, pass.apply(root))
        val expected = input.replace("/* first */ first", "/* first */ true, first")
            .replace("addProvider(second)", "addProvider(true, second)")
        assertEquals(expected, Files.readString(path))
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(expected, Files.readString(path))
    }

    @Test fun classLiteralFirstOnlyProvesItsEqualityThenArm() {
        val input = guardedParameter("if (DataGenerator.class == g.getClass()) g.addProvider(first); else g.addProvider(second);")
        val path = write(input)
        val result = ForgeDataProviders().apply(root)
        assertEquals(listOf("forge-data-provider-enabled"), result.acceptedMatches)
        assertTrue(result.skipped.single().contains("open DataGenerator parameter"))
        assertEquals(input.replace("addProvider(first)", "addProvider(true, first)"), Files.readString(path))
    }

    @Test fun classLiteralFirstStillNeedsAnExactStableReceiver() {
        for (body in listOf(
            "if (DataGenerator.class == other.getClass()) g.addProvider(first);",
            "if (DataGenerator.class == g.getClass() || enabled) g.addProvider(first);",
            "if ((DataGenerator.class) == g.getClass()) g.addProvider(first);",
            "if (DataGenerator.class == g.getClass()) { g = other; g.addProvider(first); }",
            "if (DataGenerator.class == g.getClass()) {} g.addProvider(first);",
            "if (DataGenerator.class != g.getClass()) return; g.addProvider(first);",
            "if (DataGenerator.class != g.getClass()) {} else g.addProvider(first);",
            "if (DataGenerator.class == g.getClass()) { Runnable later = () -> g.addProvider(first); }"
        )) {
            val input = guardedParameter(body)
            val path = write(input)
            val result = ForgeDataProviders().apply(root)
            assertTrue(result.changes.isEmpty(), body)
            assertEquals(emptyList<String>(), result.acceptedMatches, body)
            assertEquals(input, Files.readString(path))
        }
    }

    @Test fun classLiteralFirstDoesNotExpandGatherDataAliases() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            final class Registration {
                static void add(GatherDataEvent event, DataProvider first) {
                    DataGenerator g = event.getGenerator();
                    if (DataGenerator.class == g.getClass()) g.addProvider(first);
                }
            }
        """.trimIndent()
        val path = write(input)
        val result = ForgeDataProviders().apply(root)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.skipped.single().contains("open GatherDataEvent generator"))
        assertEquals(input, Files.readString(path))
    }

    @Test fun classLiteralFirstCannotProveAnAuthoredOwner() {
        val input = guardedParameter("if (DataGenerator.class == g.getClass()) g.addProvider(first);")
        val path = write(input)
        val extra = root.resolve("src/generated/java/net/minecraft/data/DataGenerator.java")
        Files.createDirectories(extra.parent)
        Files.writeString(extra, "package net.minecraft.data; class DataGenerator {}")
        val result = ForgeDataProviders().apply(root)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.skipped.single().contains("not proved stock"))
        assertEquals(input, Files.readString(path))
    }

    @Test fun classLiteralFirstDoesNotAdvanceAnAuthoredNameRead() {
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraftforge.common.data.LanguageProvider;
            final class Registration {
                static void add(DataGenerator g) {
                    if (DataGenerator.class == g.getClass()) g.addProvider(new Labels(g));
                }
            }
            final class Labels extends LanguageProvider {
                private int reads;
                Labels(DataGenerator g) { super(g, "sample", "it_it"); }
                @Override public String getName() { reads++; return "labels"; }
                @Override protected void addTranslations() { add("sample.count", String.valueOf(reads)); }
            }
        """.trimIndent()
        val path = write(input)
        val result = ForgeDataProviders().apply(root)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.skipped.single().contains("getName"))
        assertEquals(input, Files.readString(path))
    }
}

package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeReassignedDataGeneratorReceiverTest {
    @TempDir lateinit var project: Path

    @Test fun boundReceiverWritesHoldAndDisjointSameNamedWritesDoNot() {
        val file = project.resolve("src/main/java/Cases.java")
        Files.createDirectories(file.parent)
        val original = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            class Cases {
                DataGenerator generator;
                static class Other { DataGenerator generator; }
                void replaceLocal(GatherDataEvent event, DataGenerator replacement, DataProvider one) {
                    DataGenerator generator = event.getGenerator();
                    if (replacement != null) generator = replacement;
                    generator.addProvider(one);
                }
                void replaceEvent(GatherDataEvent event, GatherDataEvent replacement, DataProvider two) {
                    event = replacement;
                    event.getGenerator().addProvider(two);
                }
                void sameNamedFieldBeforeCapture(GatherDataEvent event, DataGenerator value, DataProvider three) {
                    generator = value;
                    DataGenerator generator = event.getGenerator();
                    generator.addProvider(three);
                }
                void laterEventWrite(GatherDataEvent event, GatherDataEvent later, DataProvider four) {
                    DataGenerator generator = event.getGenerator();
                    event = later;
                    generator.addProvider(four);
                }
                void unrelatedDisjointBinding(GatherDataEvent event, DataGenerator value, DataProvider five) {
                    DataGenerator generator = event.getGenerator();
                    new Other() {{ generator = value; }};
                    generator.addProvider(five);
                }
                void thisMethodOwnsConstructorArguments(GatherDataEvent event, DataGenerator value, DataProvider six) {
                    DataGenerator generator = event.getGenerator();
                    new java.util.concurrent.atomic.AtomicReference<DataGenerator>(generator = value) {};
                    generator.addProvider(six);
                }
            }
        """.trimIndent() + "\n"
        Files.writeString(file, original)
        val unguarded = ForgeDataProviders().apply(project)
        assertEquals(0, unguarded.changes.size)
        assertEquals(6, unguarded.skipped.size)
        assertEquals(3, unguarded.skipped.count { "data-generator receiver reassigned" in it })
        assertEquals(original, Files.readString(file))
        val closed = original.replace("generator.addProvider(", "if (generator.getClass() == DataGenerator.class) generator.addProvider(")
        val expected = listOf("three", "four", "five").fold(closed) { value, name ->
            value.replace("generator.addProvider($name)", "generator.addProvider(true, $name)")
        }
        Files.writeString(file, closed)
        val dry = ForgeDataProviders().analyze(project)
        assertEquals(3, dry.changes.size)
        assertEquals(3, dry.skipped.size)
        assertEquals(closed, Files.readString(file))
        val applied = ForgeDataProviders().apply(project)
        assertEquals(3, applied.changes.size)
        assertEquals(3, applied.skipped.size)
        assertTrue(applied.skipped.all { it.contains("data-generator receiver reassigned") })
        assertEquals(expected, Files.readString(file))
    }
    @Test fun nominallyUnrelatedAnonymousInitializerStaysUntouched() {
        val file = project.resolve("src/main/java/DisjointInitializer.java")
        Files.createDirectories(file.parent)
        val original = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            
            final class DisjointInitializer {
                private static final class OwnGenerator {
                    void addProvider(DataProvider provider) {}
                }
                private static class Other {
                    final OwnGenerator generator = new OwnGenerator();
                }
                static void schedule(GatherDataEvent event, DataProvider inside, DataProvider outside) {
                    DataGenerator generator = event.getGenerator();
                    new Other() {{ generator.addProvider(inside); }};
                    generator.addProvider(outside);
                }
            }
        """.trimIndent() + "\n"
        Files.writeString(file,original)
        val unguarded = ForgeDataProviders().apply(project)
        assertEquals(0,unguarded.changes.size)
        assertEquals(1,unguarded.skipped.size)
        assertEquals(original,Files.readString(file))
        val closed = original.replace("generator.addProvider(outside)",
            "if (generator.getClass() == DataGenerator.class) generator.addProvider(outside)")
        Files.writeString(file,closed)
        val result=ForgeDataProviders().apply(project)
        assertEquals(1,result.changes.size)
        assertTrue(result.skipped.isEmpty())
        assertEquals(closed.replace("generator.addProvider(outside)", "generator.addProvider(true, outside)"),
            Files.readString(file))
    }
}

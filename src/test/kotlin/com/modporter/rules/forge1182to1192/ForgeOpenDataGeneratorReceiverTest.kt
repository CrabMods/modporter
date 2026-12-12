package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeOpenDataGeneratorReceiverTest {
    @TempDir lateinit var workspace: Path

    @Test fun openParameterAndOpenEventLocalStayUntouchedWhileAnExactLocalChanges() {
        val leaf = workspace.resolve("src/main/java/PortFixture.java")
        Files.createDirectories(leaf.parent)
        val input = """
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            final class PortFixture {
                static void open(DataGenerator supplied, DataProvider p) { supplied.addProvider(p); }
                static void owned(GatherDataEvent event, DataProvider p) {
                    DataGenerator generated = event.getGenerator();
                    generated.addProvider(p);
                }
            }
        """.trimIndent()+"\n"
        Files.writeString(leaf,input)
        val unproved = ForgeDataProviders().apply(workspace)
        assertEquals(0,unproved.changes.size)
        assertEquals(2,unproved.skipped.size)
        assertEquals(input,Files.readString(leaf))
        val closed = input.replace("generated.addProvider(p)", "if (generated.getClass() == DataGenerator.class) generated.addProvider(p)")
        Files.writeString(leaf,closed)
        val dry = ForgeDataProviders().analyze(workspace)
        assertEquals(1,dry.changes.size)
        assertEquals(1,dry.skipped.size)
        assertEquals(closed,Files.readString(leaf))
        val applied = ForgeDataProviders().apply(workspace)
        assertEquals(1,applied.changes.size)
        assertEquals(1,applied.skipped.size)
        assertTrue(applied.skipped.single().contains("open DataGenerator parameter"))
        assertEquals(closed.replace("generated.addProvider(p)","generated.addProvider(true, p)"),Files.readString(leaf))
    }
}

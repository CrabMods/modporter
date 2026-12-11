package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeOpenDataGeneratorReceiverTest {
    @TempDir lateinit var workspace: Path

    @Test fun openNativeParameterIsNotReboundWhileExistingEventLocalStillChanges() {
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
        val dry = ForgeDataProviders().analyze(workspace)
        assertEquals(1,dry.changes.size)
        assertEquals(1,dry.skipped.size)
        assertEquals(input,Files.readString(leaf))
        val applied = ForgeDataProviders().apply(workspace)
        assertEquals(1,applied.changes.size)
        assertEquals(1,applied.skipped.size)
        assertTrue(applied.skipped.single().contains("open DataGenerator parameter"))
        assertEquals(input.replace("generated.addProvider(p)","generated.addProvider(true, p)"),Files.readString(leaf))
    }
}

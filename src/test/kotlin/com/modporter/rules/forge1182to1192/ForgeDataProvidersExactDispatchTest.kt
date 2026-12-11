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

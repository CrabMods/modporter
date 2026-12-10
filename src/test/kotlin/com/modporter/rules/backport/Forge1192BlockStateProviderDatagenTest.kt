package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192BlockStateProviderDatagenTest {
    @TempDir lateinit var root: Path
    private val dir get() = root.resolve("src/main/java/example")
    private val body = """
        package example;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraftforge.client.model.generators.BlockStateProvider;
        public final class NativeStates extends BlockStateProvider {
            public NativeStates(PackOutput output, ExistingFileHelper helper) { super(output, "example", helper); }
            @Override protected void registerStatesAndModels() {
                models().getBuilder("sentinel").ao(false);
            }
        }
    """.trimIndent()
    private val collect = """
        package example;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraftforge.data.event.GatherDataEvent;
        public final class Collector {
            public static void collect(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                PackOutput target = gen.getPackOutput();
                ExistingFileHelper helper = event.getExistingFileHelper();
                gen.addProvider(event.includeClient(), new NativeStates(target, helper));
            }
        }
    """.trimIndent()

    @Test fun `preserves paired native block datagen and client predicate`() {
        dir.createDirectories()
        val provider = dir.resolve("NativeStates.java")
        val collector = dir.resolve("Collector.java")
        provider.writeText(body)
        collector.writeText(collect)
        val analysis = Forge1192ModelProvidersDatagen.analyze(root)
        assertTrue(analysis.errors.isEmpty(), analysis.toString())
        assertEquals(2, analysis.changes.size)
        assertEquals(body, provider.readText())
        assertEquals(collect, collector.readText())
        assertEquals(analysis, Forge1192ModelProvidersDatagen.apply(root))
        assertTrue(provider.readText().contains("DataGenerator output"))
        assertTrue(provider.readText().contains("models().getBuilder(\"sentinel\").ao(false);"))
        assertTrue(collector.readText().contains("event.includeClient(), new NativeStates(gen, helper)"))
        assertTrue(Forge1192ModelProvidersDatagen.apply(root).changes.isEmpty())
    }

    @Test fun `separate output or extensible provider leaves the pair unchanged`() {
        dir.createDirectories()
        val provider = dir.resolve("NativeStates.java")
        val collector = dir.resolve("Collector.java")
        for ((source, use) in listOf(
            body.replace("public final class", "public class") to collect,
            body to collect.replace("gen.getPackOutput()", "new PackOutput(java.nio.file.Path.of(\"foreign\"))"),
        )) {
            provider.writeText(source)
            collector.writeText(use)
            val result = Forge1192ModelProvidersDatagen.apply(root)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(source, provider.readText())
            assertEquals(use, collector.readText())
        }
    }
}

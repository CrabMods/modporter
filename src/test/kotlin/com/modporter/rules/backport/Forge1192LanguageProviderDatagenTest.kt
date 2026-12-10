package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192LanguageProviderDatagenTest {
    @TempDir lateinit var root: Path

    private val body = """
        package example;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.common.data.LanguageProvider;
        public final class NativeLang extends LanguageProvider {
            public NativeLang(PackOutput output) { super(output, "example", "ja_jp"); }
            @Override protected void addTranslations() {
                add("example.stone", "石 %s");
            }
        }
    """.trimIndent()

    private val gather = """
        package example;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.data.event.GatherDataEvent;
        public final class Collector {
            public static void collect(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                PackOutput output = gen.getPackOutput();
                gen.addProvider(event.includeClient(), new NativeLang(output));
            }
        }
    """.trimIndent()

    @Test fun `preserves locale text and client gating`() {
        val dir = root.resolve("src/main/java/example").createDirectories()
        val provider = dir.resolve("NativeLang.java").also { it.writeText(body) }
        val collector = dir.resolve("Collector.java").also { it.writeText(gather) }
        val dry = Forge1192ModelProvidersDatagen.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(body, provider.readText())
        assertEquals(gather, collector.readText())
        assertEquals(dry, Forge1192ModelProvidersDatagen.apply(root))
        assertTrue(provider.readText().contains("DataGenerator output"))
        assertTrue(provider.readText().contains("super(output, \"example\", \"ja_jp\");"))
        assertTrue(provider.readText().contains("add(\"example.stone\", \"石 %s\");"))
        assertTrue(collector.readText().contains("event.includeClient(), new NativeLang(gen)"))
        assertTrue(Forge1192ModelProvidersDatagen.apply(root).changes.isEmpty())
    }

    @Test fun `custom locale or foreign output leaves both files unchanged`() {
        val dir = root.resolve("src/main/java/example").createDirectories()
        val provider = dir.resolve("NativeLang.java")
        val collector = dir.resolve("Collector.java")
        for ((source, use) in listOf(
            body.replace("\"ja_jp\");", "Locale.getDefault().toString());") to gather,
            body to gather.replace("gen.getPackOutput()", "new PackOutput(java.nio.file.Path.of(\"foreign\"))"),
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

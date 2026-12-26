package com.modporter.transforms

import com.modporter.core.transforms.text.SrgSourceRemapper
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SrgSourceRemapperTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `remaps executable SRG field and method ids while preserving comments params and prose strings`() {
        val source = """
            package com.example;

            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.alchemy.PotionUtils;
            import net.minecraft.world.level.ChunkPos;

            public class Sample {
                // Keep comment m_20148_ and f_45578_ intact
                /* Block comment m_9236_ */
                public String run(Entity p_12345_, ChunkPos pos, ItemStack stack) {
                    var id = p_12345_.m_20148_();
                    int x = pos.f_45578_;
                    var potion = PotionUtils.m_43579_(stack);
                    String note = "note m_20148_ here";
                    String block = \"\"\"
                        text block m_20148_ intact
                        \"\"\";
                    return id.toString() + x + potion + note + block;
                }
            }
        """.trimIndent()

        val result = SrgSourceRemapper.remapSource(source, "src/main/java/com/example/Sample.java")

        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(3, result.replacedCount)
        assertTrue(result.content.contains("p_12345_.getUUID()"), result.content)
        assertTrue(result.content.contains("int x = pos.x;"), result.content)
        assertTrue(result.content.contains("PotionUtils.getPotion(stack)"), result.content)
        assertTrue(result.content.contains("// Keep comment m_20148_ and f_45578_ intact"), result.content)
        assertTrue(result.content.contains("/* Block comment m_9236_ */"), result.content)
        assertTrue(result.content.contains("\"note m_20148_ here\""), result.content)
        assertTrue(result.content.contains("text block m_20148_ intact"), result.content)
    }

    @Test
    fun `remaps exact SRG string literals and descriptor tokens while keeping unknown literals untouched`() {
        val source = """
            package com.example;

            public class MixinSample {
                @Accessor("f_46442_")
                int getField();

                @Inject(method = "m_7731_")
                void hook() {}

                void reflect() throws Exception {
                    Object.class.getDeclaredField("f_20935_");
                    Object.class.getDeclaredField("f_999999_");
                    String desc = "Lnet/minecraft/world/level/Level;m_7731_(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z";
                }
            }
        """.trimIndent()

        val result = SrgSourceRemapper.remapSource(source, "src/main/java/com/example/MixinSample.java")

        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(result.content.contains("""@Accessor("levelData")"""), result.content)
        assertTrue(result.content.contains("""@Inject(method = "setBlock")"""), result.content)
        assertTrue(result.content.contains("""getDeclaredField("useItem")"""), result.content)
        assertTrue(result.content.contains("""getDeclaredField("f_999999_")"""), result.content)
        assertTrue(result.content.contains("Level;setBlock(Lnet/minecraft/core/BlockPos;"), result.content)
    }

    @Test
    fun `fails loudly on unknown executable SRG identifier`() {
        val source = """
            package com.example;

            public class UnknownSrg {
                void call(Object target) {
                    target.m_999999_();
                }
            }
        """.trimIndent()

        val result = SrgSourceRemapper.remapSource(source, "src/main/java/com/example/UnknownSrg.java")

        assertEquals(1, result.errors.size, result.errors.joinToString("\n"))
        assertTrue(result.errors.single().contains("m_999999_"), result.errors.single())
        assertTrue(result.errors.single().contains("UnknownSrg.java:5"), result.errors.single())
        assertTrue(result.content.contains("target.m_999999_();"), result.content)
    }

    @Test
    fun `text replacement pass remaps SRG before text rules`() {
        val projectDir = tempDir.resolve("srg-text-pass")
        val pkgDir = projectDir.resolve("src/main/java/com/example")
        pkgDir.createDirectories()
        val file = pkgDir.resolve("EntityCheck.java")
        file.writeText("""
            package com.example;

            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.alchemy.PotionUtils;

            public class EntityCheck {
                Object check(Entity entity, ItemStack stack) {
                    var id = entity.m_20148_();
                    var potion = PotionUtils.m_43579_(stack);
                    return id.toString() + potion;
                }
            }
        """.trimIndent())

        val pass = TextReplacementPass(MappingDatabase.load("/mappings/forge2neo"))
        val analyzed = pass.analyze(projectDir)
        assertTrue(analyzed.errors.isEmpty(), analyzed.errors.joinToString("\n"))
        assertTrue(analyzed.changes.any { it.ruleId == SrgSourceRemapper.RULE_ID }, analyzed.changes.joinToString("\n") { it.ruleId })

        val applied = pass.apply(projectDir)
        assertTrue(applied.errors.isEmpty(), applied.errors.joinToString("\n"))
        val text = file.readText()
        assertFalse(text.contains("m_20148_"), text)
        assertFalse(text.contains("m_43579_"), text)
        assertTrue(text.contains("entity.getUUID()"), text)
    }
}

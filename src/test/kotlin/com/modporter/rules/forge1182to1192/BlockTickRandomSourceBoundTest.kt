package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class BlockTickRandomSourceBoundTest {
    @TempDir lateinit var project: Path

    @Test fun zeroNegativeSignedHexAndDynamicBoundAllRefuse() {
        for (bound in listOf("0","-7","0xffffffff","incoming")) {
            val file = fixture("seeded.nextInt($bound)")
            val old = file.readText()
            val pass = BlockTickRandomSource()
            for (result in listOf(pass.analyze(project),pass.apply(project))) {
                assertEquals(0,result.changeCount)
                assertTrue(result.skipped.single().contains("bound not proved positive"))
            }
            assertEquals(old,file.readText())
        }
    }

    @Test fun positiveHexWithTransparentParensAndUnboundedDrawStillPort() {
        for (call in listOf("seeded.nextInt((0x7f))","seeded.nextInt()")) {
            val file = fixture(call)
            val original = file.readText()
            val result = BlockTickRandomSource().apply(project)
            assertEquals(1,result.changeCount)
            assertTrue(result.skipped.isEmpty())
            assertEquals(original.replace("Random seeded","net.minecraft.util.RandomSource seeded"),file.readText())
        }
    }

    private fun fixture(call:String): Path {
        val file = project.resolve("src/main/java").createDirectories().resolve("Reader.java")
        file.writeText("""
            import java.util.Random;
            import net.minecraft.world.level.Level;
            public final class Reader {
                public static int read(Level level, int incoming) {
                    Random seeded = level.getRandom();
                    return $call;
                }
            }
        """.trimIndent())
        return file
    }
}

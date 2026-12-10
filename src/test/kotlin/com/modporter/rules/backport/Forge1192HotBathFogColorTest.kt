package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192HotBathFogColorTest {
    @TempDir lateinit var dir: Path

    private val from = "org.joml.Vector3f"
    private val to = "com.mojang.math.Vector3f"
    private val api = "net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions"
    private val palette = """
        package example;
        import $from;
        final class Palette {
            static final Vector3f DEFAULT_FOG_COLOR = new Vector3f(0.2f, 0.4f, 0.8f);
        }
    """.trimIndent()
    private val hook = """
        package example;
        import net.minecraft.client.Camera;
        import net.minecraft.client.multiplayer.ClientLevel;
        import $api;
        import $from;
        final class Hook implements IClientFluidTypeExtensions {
            @Override
            public Vector3f modifyFogColor(Camera camera, float partial, ClientLevel level, int distance,
                                           float darken, Vector3f incoming) {
                return Palette.DEFAULT_FOG_COLOR;
            }
        }
    """.trimIndent()

    private fun put(path: String, text: String) = dir.resolve("src/main/java/$path").also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    private fun planned(hookPreimage: String = hook): Forge1192FogColorCohort {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val p = parser.parse(palette).result.orElseThrow()
        val h = parser.parse(hookPreimage).result.orElseThrow()
        return Forge1192FogColorCohort(listOf(
            FogColorCarrier("example/Palette.java", fogColorTokenShape(p)!!, 2, 1, false),
            FogColorCarrier("example/Hook.java", fogColorTokenShape(h)!!, 2, 0, true),
        ))
    }

    @Test fun `retargets only the verified whole cohort preserving every other byte`() {
        val p = "// comment trivia stays\r\n" + palette.replace("\n", "\r\n")
        val h = hook.replace("    ", "\t")
        val paletteFile = put("example/Palette.java", p)
        val hookFile = put("example/Hook.java", h)
        val unrelated = "package example; import $from; class Other { Vector3f axes() { return new Vector3f(); } }"
        val otherFile = put("example/Other.java", unrelated)
        val pass = planned()
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(p, paletteFile.readText())
        assertEquals(h, hookFile.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(p.replace(from, to), paletteFile.readText())
        assertEquals(h.replace(from, to), hookFile.readText())
        assertEquals(unrelated, otherFile.readText())
        val second = pass.apply(dir)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `changed vector arithmetic or callback binding refuses all writes`() {
        val paletteFile = put("example/Palette.java", palette)
        val modified = hook.replace("Palette.DEFAULT_FOG_COLOR;", "Palette.DEFAULT_FOG_COLOR.mul(2);")
        val hookFile = put("example/Hook.java", modified)
        val result = planned().apply(dir)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
        assertContains(result.errors.single(), "carrier shape changed")
        assertEquals(palette, paletteFile.readText())
        assertEquals(modified, hookFile.readText())
    }

    @Test fun `a same named unrelated interface cannot establish the old Forge hook even with a matching token pin`() {
        val unrelated = hook.replace("import $api;", "import unrelated.IClientFluidTypeExtensions;")
        val paletteFile = put("example/Palette.java", palette)
        val hookFile = put("example/Hook.java", unrelated)
        val result = planned(hookPreimage = unrelated).apply(dir)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
        assertContains(result.errors.single(), "not the exact Forge fog-color override")
        assertEquals(palette, paletteFile.readText())
        assertEquals(unrelated, hookFile.readText())
    }

    @Test fun `missing carrier or mixed import cohort fails atomically`() {
        val paletteFile = put("example/Palette.java", palette)
        val partial = planned().apply(dir)
        assertTrue(partial.errors.isNotEmpty() && partial.changes.isEmpty(), partial.toString())
        assertEquals(palette, paletteFile.readText())
        val already = hook.replace(from, to)
        val hookFile = put("example/Hook.java", already)
        val mixed = planned().apply(dir)
        assertTrue(mixed.errors.isNotEmpty() && mixed.changes.isEmpty(), mixed.toString())
        assertContains(mixed.errors.single(), "partially migrated cohort")
        assertEquals(palette, paletteFile.readText())
        assertEquals(already, hookFile.readText())
    }

    @Test fun `actual HotBath pass never rewrites an unrelated owner`() {
        val unrelated = hook.replace("package example;", "package unrelated;")
        val file = put("unrelated/Hook.java", unrelated)
        val result = Forge1192HotBathFogColor.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(unrelated, file.readText())
    }
}

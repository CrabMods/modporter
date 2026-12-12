package com.modporter.transforms

import com.modporter.core.transforms.structural.NativeIntegerBoundEndpoints
import com.modporter.core.transforms.structural.StructuralRefactorPass
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeIntegerBoundEndpointsTest {
    @TempDir lateinit var project: Path

    private val source="""
        package probe;
        import net.minecraft.advancements.critereon.MinMaxBounds;
        class FreshName {
            private final MinMaxBounds.Ints limit=null;
            Integer endpoint(MinMaxBounds.Ints value, MinMaxBounds.Doubles unrelated) {
                double other=unrelated.getMin();
                final MinMaxBounds.Ints local=value;
                return java.util.Objects.equals(value.getMin(), limit.getMax())
                    ? local.getMin() : (value).getMax(/*keep*/);
            }
        }
    """.trimIndent()

    private val expected=source.replace("value.getMin()", "value.min().orElse(null)")
        .replace("limit.getMax()", "limit.max().orElse(null)")
        .replace("local.getMin()", "local.min().orElse(null)")
        .replace("(value).getMax(/*keep*/)", "(value).max(/*keep*/).orElse(null)")

    @Test fun `bounded native owner preserves bytes order and nullable endpoint`() {
        assertEquals(expected, NativeIntegerBoundEndpoints.migrate(source))
        assertEquals(expected, NativeIntegerBoundEndpoints.migrate(expected))
        val crlf=source.replace("\n","\r\n")
        assertEquals(expected.replace("\n","\r\n"), NativeIntegerBoundEndpoints.migrate(crlf))
        assertEquals(source, NativeIntegerBoundEndpoints.migrate(source) { true })
    }

    @Test fun `production pass emits registered rule and leaves wrong owner untouched`() {
        val target=project.resolve("src/main/java/probe").createDirectories().resolve("FreshName.java")
        target.writeText(source)
        val result=StructuralRefactorPass().apply(project)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertTrue(result.changes.any { it.ruleId==NativeIntegerBoundEndpoints.RULE_ID })
        assertTrue(target.readText().contains("unrelated.getMin()"))
        assertTrue(target.readText().contains("java.util.Objects.equals(value.min().orElse(null), limit.max().orElse(null))"))
        assertTrue(target.readText().contains("? local.min().orElse(null) : (value).max(/*keep*/).orElse(null)"))
    }
}

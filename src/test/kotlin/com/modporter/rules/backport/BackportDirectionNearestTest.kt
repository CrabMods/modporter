package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportDirectionNearestTest {
    @TempDir lateinit var root: Path
    private val good = """
        package sample;
        import net.minecraft.core.Direction;
        import net.minecraft.world.phys.Vec3;
        final class VectorProbe {
            static Direction nearest(Vec3 v) {
                return Direction.getApproximateNearest(v.x, v.y, v.z);
            }
        }
    """.trimIndent()

    private fun write(value: String): Path {
        val path = root.resolve("src/main/java/sample/VectorProbe.java")
        Files.createDirectories(path.parent)
        return Files.writeString(path, value)
    }

    @Test fun exactBoundCoordinateCallOnlyRenamesTheToken() {
        val input = good.replace("\n", "\r\n")
        val path = write(input)
        val plan = BackportIdentifierPass().analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertEquals(input.replace("getApproximateNearest", "getNearest"), plan.changes.single().after)
        assertEquals(input, Files.readString(path))
        val alternate = good.replace("import net.minecraft.core.Direction;\n", "")
            .replace("Direction", "net.minecraft.core.Direction")
        write(alternate)
        assertEquals(alternate.replace("getApproximateNearest", "getNearest"),
            BackportIdentifierPass().analyze(root).changes.single().after)
    }

    @Test fun unknownAndAmbiguousBindingsNeverGetMapped() {
        val other = good.replace("net.minecraft.core.Direction", "other.Direction")
        val path = write(other)
        assertTrue(BackportIdentifierPass().analyze(root).changes.isEmpty())
        assertEquals(other, Files.readString(path))
        for (unsupported in listOf(
            good.replace("v.x, v.y, v.z", "v.z, v.y, v.x"),
            good.replace("v.x, v.y, v.z", "v"),
            good.replace("Vec3 v", "Vec3 v, Vec3 other").replace("v.z", "other.z"),
            good.replace("net.minecraft.world.phys.Vec3", "other.Vec3"),
            good.replace("return Direction.", "Object Direction = null; return Direction."),
            good.replace("return Direction.getApproximateNearest(v.x, v.y, v.z);", "return Direction::getApproximateNearest;")
        )) {
            write(unsupported)
            val plan = BackportIdentifierPass().apply(root)
            assertTrue(plan.errors.isNotEmpty(), unsupported)
            assertTrue(plan.changes.isEmpty(), unsupported)
            assertEquals(unsupported, Files.readString(path))
        }
    }
}

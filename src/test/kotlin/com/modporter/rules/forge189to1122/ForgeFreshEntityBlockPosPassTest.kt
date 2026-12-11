package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeFreshEntityBlockPosPassTest {
    @TempDir lateinit var root: Path
    @Test fun writesExactEntitySnapshotThenIsIdempotent() {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank())
        val profile = root.resolve("profile")
        Files.writeString(profile, "${ForgeFreshIntBlockPosPass.entitySnapshotProfile}\n$old\n$target\n")
        val project = Files.createDirectory(root.resolve("project"))
        val dir = Files.createDirectories(project.resolve("src/main/java"))
        val path = dir.resolve("Sample.java")
        val original = "import net.minecraft.util.BlockPos; import net.minecraft.entity.Entity; class Sample { int use(Entity e) {final BlockPos p = new BlockPos(e);return p.getZ();} }"
        Files.writeString(path, original)
        val pass = ForgeFreshIntBlockPosPass(profile, entitySnapshot = true)
        assertEquals(1, pass.analyze(project).changes.size)
        assertEquals(original, Files.readString(path))
        assertEquals(1, pass.apply(project).changes.size)
        assertEquals(original.replace("util.BlockPos", "util.math.BlockPos"), Files.readString(path))
        val repeated = pass.apply(project)
        assertTrue(repeated.errors.isEmpty())
        assertTrue(repeated.changes.isEmpty())
    }
}

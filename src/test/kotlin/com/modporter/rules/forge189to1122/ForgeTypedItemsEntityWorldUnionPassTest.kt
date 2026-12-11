package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedItemsEntityWorldUnionPassTest {
    @TempDir lateinit var root: Path
    @Test fun writesBothOwnersOnceThenIsIdempotent() {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank())
        val profile = root.resolve("profile")
        Files.writeString(profile, "${ForgeTypedItemsEntityWorldUnionPass.profile}\n$old\n$target\n")
        val project = Files.createDirectory(root.resolve("project"))
        val dir = Files.createDirectories(project.resolve("src/main/java"))
        val path = dir.resolve("Sample.java")
        val original = "import net.minecraft.entity.Entity; import net.minecraft.init.Items; class Sample { Object[] use(Entity e) {return new Object[]{ e.worldObj, Items.bone };} }"
        Files.writeString(path, original)
        val pass = ForgeTypedItemsEntityWorldUnionPass(profile)
        assertEquals(1, pass.analyze(project).changes.size)
        assertEquals(original, Files.readString(path))
        assertEquals(1, pass.apply(project).changes.size)
        assertEquals(original.replace(".worldObj", ".world").replace(".bone", ".BONE"), Files.readString(path))
        val repeated = pass.apply(project)
        assertTrue(repeated.errors.isEmpty())
        assertTrue(repeated.changes.isEmpty())
    }
}

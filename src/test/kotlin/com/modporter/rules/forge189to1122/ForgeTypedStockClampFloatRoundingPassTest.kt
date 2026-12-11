package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedStockClampFloatRoundingPassTest {
    @TempDir lateinit var root: Path
    @Test fun writesExactClampAndFloatRoundingInOneUnit() {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank())
        val profile = root.resolve("profile")
        Files.writeString(profile, "${ForgeTypedStockClampFloatRoundingPass.profile}\n$old\n$target\n")
        val project = Files.createDirectory(root.resolve("project"))
        val dir = Files.createDirectories(project.resolve("src/main/java"))
        val path = dir.resolve("Sample.java")
        val original = "import net.minecraft.util.MathHelper; class Sample { int use(float in) {return MathHelper.clamp_int(MathHelper.floor_float(in),0,MathHelper.ceiling_float_int(in));} }"
        Files.writeString(path, original)
        val pass = ForgeTypedStockClampFloatRoundingPass(profile)
        assertEquals(1, pass.analyze(project).changes.size)
        assertEquals(original, Files.readString(path))
        assertEquals(1, pass.apply(project).changes.size)
        assertEquals(original.replace("util.MathHelper", "util.math.MathHelper").replace(".clamp_int", ".clamp").replace(".floor_float",".floor").replace(".ceiling_float_int",".ceil"), Files.readString(path))
        val repeated = pass.apply(project)
        assertTrue(repeated.errors.isEmpty())
        assertTrue(repeated.changes.isEmpty())
    }
}

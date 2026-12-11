package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedPartialMathCohortPassTest {
    @TempDir lateinit var temp: Path
    private val importOld = "import net.minecraft.util.MathHelper;\n"
    private fun profile(): Path {
        val value = System.getenv("MODPORTER_FORGE189_PRIMITIVE_MATH_INPUTS")
        assumeTrue(!value.isNullOrBlank())
        return Path.of(requireNotNull(value))
    }
    private fun project() = Files.createDirectory(temp.resolve("project"))
    private fun source(root:Path,name:String,text:String):Path {
        val path = root.resolve("src/main/java").resolve(name)
        Files.createDirectories(path.parent)
        return Files.writeString(path,text)
    }
    @Test fun twoGuardedUnitsAndAlreadyPortedNoOp() {
        val pass = ForgeTypedPartialMathCohortPass(profile())
        val root=project()
        val a=source(root,"Alpha.java",importOld+"class Alpha { int step(float f){return MathHelper.ceiling_float_int(f);} }")
        val b=source(root,"Beta.java",importOld+"class Beta { int step(short n){return MathHelper.clamp_int(n,0,32);} }")
        val original=mapOf(a to Files.readString(a),b to Files.readString(b))
        assertEquals(2,pass.analyze(root).changes.size)
        original.forEach { (p,s) -> assertEquals(s,Files.readString(p)) }
        val wrote = pass.apply(root)
        assertEquals(2,wrote.changes.size)
        assertEquals(2,wrote.acceptedMatches.size)
        assertTrue(wrote.errors.isEmpty())
        assertTrue(Files.readString(a).contains("MathHelper.ceil(f)"))
        assertTrue(Files.readString(b).contains("MathHelper.clamp(n,0,32)"))
        val repeat = pass.apply(root)
        assertTrue(repeat.errors.isEmpty())
        assertTrue(repeat.changes.isEmpty())
    }
    @Test fun unsupportedNativeMethodLeavesBothSourceFilesAlone() {
        val pass = ForgeTypedPartialMathCohortPass(profile())
        val root=project()
        val a=source(root,"Alpha.java",importOld+"class Alpha { int step(float f){return MathHelper.ceiling_float_int(f);} }")
        val b=source(root,"Beta.java",importOld+"class Beta { float step(float f){return MathHelper.sin(f);} }")
        val original=mapOf(a to Files.readString(a),b to Files.readString(b))
        val wrote=pass.apply(root)
        assertTrue(wrote.changes.isEmpty())
        assertEquals(1,wrote.refusals.size)
        original.forEach { (p,s) -> assertEquals(s,Files.readString(p)) }
    }
    @Test fun wrapsNoAlternativeJavaRoot() {
        val pass = ForgeTypedPartialMathCohortPass(profile())
        val root=project()
        val item=source(root,"Alpha.java",importOld+"class Alpha { int step(float f){return MathHelper.ceiling_float_int(f);} }")
        val other=Files.createDirectories(root.resolve("some/other")).resolve("Extra.java")
        Files.writeString(other,"class Extra {}")
        val original=Files.readString(item)
        val attempted=pass.apply(root)
        assertTrue(attempted.errors.any { "Alternate" in it })
        assertTrue(attempted.changes.isEmpty())
        assertEquals(original,Files.readString(item))
    }
}

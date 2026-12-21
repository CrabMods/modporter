package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122ActionResultConstructorPassTest {
    @TempDir
    lateinit var project: Path

    private val original = """
        package fixture;
        import net.minecraft.util.ActionResult;
        import net.minecraft.util.EnumActionResult;
        public final class Probe {
            static String pick(Object v) { return "object"; }
            static String pick(String v) { return "string"; }
            static ActionResult<CharSequence> pickStatus(boolean flag) {
                return ActionResult.newResult(flag ? EnumActionResult.PASS : EnumActionResult.FAIL, pick("x"));
            }
            static ActionResult<String> empty() { return ActionResult.newResult(null, null); }
        }
    """.trimIndent() + "\n"

    private fun input(source: String = original): Path {
        val path = project.resolve("src/main/java/fixture/Probe.java")
        Files.createDirectories(path.parent)
        Files.writeString(path, source)
        return path
    }

    private fun pins(): Pair<Path, Path> {
        val old = System.getProperty("modporter.test.forge1122.namedJar")?.let(Path::of)
        val target = System.getProperty("modporter.test.forge1165.stockActionResultNamedJar")?.let(Path::of)
        assumeTrue(old != null && target != null, "native ActionResult tests require both exact named Forge pins")
        return requireNotNull(old) to requireNotNull(target)
    }

    private fun pass(): Forge1122ActionResultConstructorPass {
        val (old, target) = pins()
        return Forge1122ActionResultConstructorPass(old.toString(), target.toString(), null)
    }

    @Test
    fun missingPinIsAnOrdinaryNoOp() {
        val file = input()
        val result = Forge1122ActionResultConstructorPass(null, null, null).apply(project)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.errors.isEmpty())
        assertEquals(original, Files.readString(file))
    }

    @Test
    fun mismatchedArtifactsNeverWrite() {
        val file = input()
        val other = project.resolve("wrong.jar")
        Files.writeString(other, "not a locked SDK")
        val result = Forge1122ActionResultConstructorPass(other.toString(), other.toString(), null).apply(project)
        assertTrue(result.changes.isEmpty())
        assertFalse(result.errors.isEmpty())
        assertEquals(original, Files.readString(file))
    }

    @Test
    fun realConstructorRetainsGenericAndOperandBinding() {
        val file = input()
        val pass = pass()
        val dry = pass.analyze(project)
        assertEquals(1, dry.changes.size)
        assertEquals(original, Files.readString(file))
        val installed = pass.apply(project)
        assertEquals(1, installed.changes.size)
        assertTrue(installed.errors.isEmpty())
        val updated = Files.readString(file)
        assertTrue(updated.contains("new ActionResult<>(flag ? ActionResultType.PASS : ActionResultType.FAIL, pick(\"x\"))"))
        assertTrue(updated.contains("new ActionResult<>(null, null)"))
        val (old, target) = pins()
        val legacy = ActionResultJavacPair.check(old, "Probe", original, true)
        assertEquals(2, legacy.size)
        assertEquals(legacy, ActionResultJavacPair.check(target, "Probe", updated, false))
    }

    @Test
    fun volatileQualifierIsARealSourceRead() {
        val source = original.replace("class Probe {", "class Probe { static volatile ActionResult<Object> ActionResult;")
        val file = input(source)
        val result = pass().apply(project)
        assertTrue(result.changes.isEmpty())
        assertEquals(source, Files.readString(file))
    }

    @Test
    fun indirectOrdinalAndValuesStayUnchanged() {
        val pass = pass()
        for (extra in listOf(
            "static int observe() { return pickStatus(true).getType().ordinal(); }",
            "static int observe() { return EnumActionResult.values()[0].ordinal(); }",
            "static EnumActionResult observe() { return EnumActionResult.PASS; }",
        )) {
            val source=original.replace("class Probe {","class Probe { $extra")
            val file=input(source)
            val result=pass.apply(project)
            assertTrue(result.changes.isEmpty())
            assertEquals(source,Files.readString(file))
        }
    }

    @Test
    fun targetOverloadDriftCannotReuseOriginalReceipt() {
        val (old, target) = pins()
        val targetSrc=original.replace("EnumActionResult","ActionResultType")
            .replace("ActionResult.newResult","new ActionResult<>")
        val originalProof=ActionResultJavacPair.check(old,"Probe",original,true)
        assertEquals(originalProof,ActionResultJavacPair.check(target,"Probe",targetSrc,false))
        val rebound=targetSrc.replace("static String pick(String v)","static String different(String v)")
        assertNotEquals(originalProof,ActionResultJavacPair.check(target,"Probe",rebound,false))
    }
}

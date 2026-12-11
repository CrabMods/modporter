package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeReportedCrashTest {
    @TempDir lateinit var root: Path
    @Test fun `exact direct throw relocates without exposing declared exception ABI`() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeReportedCrashPass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val pass=Forge1122NativeReportedCrashPass(old,target,null)
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent)
        val raw="""
          import net.minecraft.crash.CrashReport;
          import net.minecraft.util.ReportedException;
          class Probe {
             void throwReport(CrashReport report) { throw new ReportedException(report); }
          }
        """.trimIndent()
        Files.writeString(file,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue("import net.minecraft.crash.ReportedException;" in Files.readString(file))
        val no=raw.replace("CrashReport report) {", "CrashReport report) throws ReportedException {")
        Files.writeString(file,no)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(no,Files.readString(file))
        val observed=raw.replace("throw new ReportedException(report);",
            "try { throw new ReportedException(report); } catch (RuntimeException e) { throw new AssertionError(e.getClass().getName()); }")
        Files.writeString(file,observed)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(observed,Files.readString(file))
    }
}

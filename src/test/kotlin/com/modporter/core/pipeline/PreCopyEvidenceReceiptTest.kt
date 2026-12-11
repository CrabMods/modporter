package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PreCopyEvidenceReceiptTest {
    @TempDir lateinit var tmp: Path
    private fun sha(bytes:ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test fun capturesIndependentPhysicalFactsWithoutCreatingOutput() {
        val work=tmp.toRealPath()
        val project=Files.createDirectory(work.resolve("src"))
        val evidence=Files.createDirectory(work.resolve("evidence"))
        val dest=work.resolve("new-output")
        val gradle=Files.writeString(evidence.resolve("compile.txt"),"observed JavaCompile metadata\n")
        val loader=Files.writeString(evidence.resolve("loader.txt"),"observed loader discovery metadata\n")
        val content=PreCopyEvidenceReceipt.schema+"\n"+
            "gradle.compile\tcompile.txt\t${sha(Files.readAllBytes(gradle))}\n"+
            "loader.discovery\tloader.txt\t${sha(Files.readAllBytes(loader))}\n"
        val receipt=Files.writeString(work.resolve("receipt"),content)
        val authority=PreCopyEvidenceReceipt.Authority(sha(content.toByteArray()),listOf(
            PreCopyEvidenceReceipt.InputRole("gradle.compile",evidence,256),
            PreCopyEvidenceReceipt.InputRole("loader.discovery",evidence,256)))
        val snapshot=PreCopyEvidenceReceipt.observe(project,dest,receipt,authority)
        assertEquals(listOf(gradle,loader),snapshot.files.map{it.path})
        assertEquals(snapshot,PreCopyEvidenceReceipt.recheck(snapshot,receipt,authority))
        assertFalse(Files.exists(dest))
        Files.writeString(loader,"changed physical evidence\n")
        assertFailsWith<IllegalArgumentException> { PreCopyEvidenceReceipt.recheck(snapshot,receipt,authority) }
        assertFalse(Files.exists(dest))
    }

    @Test fun refusesCanonicalTraversalAndADestinationThatAlreadyExists() {
        val work=tmp.toRealPath()
        val project=Files.createDirectory(work.resolve("src"))
        val evidence=Files.createDirectory(work.resolve("evidence"))
        val real=Files.writeString(work.resolve("outside.txt"),"outside permitted evidence\n")
        val dest=work.resolve("new-output")
        val text=PreCopyEvidenceReceipt.schema+"\n"+
            "loader.discovery\t../outside.txt\t${sha(Files.readAllBytes(real))}\n"
        val r=Files.writeString(work.resolve("receipt"),text)
        val authority=PreCopyEvidenceReceipt.Authority(sha(text.toByteArray()),
            listOf(PreCopyEvidenceReceipt.InputRole("loader.discovery",evidence,512)))
        assertFailsWith<IllegalArgumentException> { PreCopyEvidenceReceipt.observe(project,dest,r,authority) }
        assertFalse(Files.exists(dest))
        Files.createDirectory(dest)
        val marker=Files.writeString(dest.resolve("keep"),"do not modify")
        assertFailsWith<IllegalArgumentException> { PreCopyEvidenceReceipt.observe(project,dest,r,authority) }
        assertEquals("do not modify",Files.readString(marker))
    }

    @Test fun refusesWindowsAliasAndUnapprovedOrderedRoles() {
        val work=tmp.toRealPath()
        val project=Files.createDirectory(work.resolve("src"))
        val evidence=Files.createDirectory(work.resolve("evidence"))
        val dest=work.resolve("new-output")
        val fixture=Files.writeString(evidence.resolve("ordinary.txt"),"physical compiler information")
        val digest=sha(Files.readAllBytes(fixture))
        val r=work.resolve("receipt")
        for (row in listOf("gradle.compile\tNUL.txt\t$digest","loader.discovery\tordinary.txt\t$digest")) {
            val text=PreCopyEvidenceReceipt.schema+"\n"+row+"\n"
            Files.writeString(r,text)
            val auth=PreCopyEvidenceReceipt.Authority(sha(text.toByteArray()),
                listOf(PreCopyEvidenceReceipt.InputRole("gradle.compile",evidence,256)))
            assertFailsWith<IllegalArgumentException> { PreCopyEvidenceReceipt.observe(project,dest,r,auth) }
            assertFalse(Files.exists(dest))
        }
    }
}

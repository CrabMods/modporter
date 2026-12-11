package com.modporter.platforms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class NativeGradleCompilerFactsTest {
    @TempDir
    lateinit var fixture: Path

    private fun sha(path: Path): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))

    @Test
    fun actualSourcesAndNarrowJdk8FlagsAreBoundBeforeUse() {
        val root=fixture.toRealPath()
        val a=Files.writeString(root.resolve("A.java"),"class A {B b;}")
        val b=Files.writeString(root.resolve("B.java"),"class B {}")
        val exact=mapOf(a to sha(a), b to sha(b))
        val body=listOf("compiler-facts","2",a.toString(),b.toString(),"1.8","1.8","UTF-8","-proc:none")
        assertEquals(listOf(a,b),Gradle214NativeProjectArchiveObserver.validatedCompilerFacts(root,body,exact).first)
        val omitted=listOf("compiler-facts","1",a.toString(),"1.8","1.8","UTF-8","-proc:none")
        assertThrows(IllegalArgumentException::class.java) {
            Gradle214NativeProjectArchiveObserver.validatedCompilerFacts(root,omitted,exact)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Gradle214NativeProjectArchiveObserver.validatedCompilerFacts(root,body.dropLast(1)+"-proc:only",exact)
        }
        Files.writeString(b,"class B {long modified;}")
        assertThrows(IllegalArgumentException::class.java) {
            Gradle214NativeProjectArchiveObserver.validatedCompilerFacts(root,body,exact)
        }
    }

    @Test
    fun duplicateOrUnframedNativeFactRecordsNeverBecomeACensus() {
        val root=fixture.toRealPath()
        val a=Files.writeString(root.resolve("A.java"),"class A {}")
        val exact=mapOf(a to sha(a))
        val flags=listOf("1.8","1.8","UTF-8","-proc:none")
        for (invalid in listOf(
            listOf("compiler-facts","2",a.toString(),a.toString()) + flags,
            listOf("unapproved-schema","1",a.toString()) + flags,
            listOf("compiler-facts","1",a.toString()) + flags + "unexpected",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                Gradle214NativeProjectArchiveObserver.validatedCompilerFacts(root,invalid,exact)
            }
        }
    }
}

package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165NonNullListTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.NonNullList"
    private val target = "net.minecraft.core.NonNullList"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeNonNullList.$it")
        }
        assumeTrue(configured.all { it != null }, "Native list SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165NonNullListPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun privateFieldFactoryAndFixedGenericArgumentKeepClosedConsumers() {
        val p=source("""
            private final NonNullList<String> a=NonNullList.create();
            void add(String value){this.a.add(value);}
            int sum(){int n=0; for(String s:this.a)n+=s.length();return n+a.size();}
        """)
        val base=Files.readString(p)
        val pass=Forge1165NonNullListPass(profile())
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(base,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        assertTrue("private final $target<String> a=$target.create()" in Files.readString(p))
        assertTrue("this.a.add(value)" in Files.readString(p))
    }

    @Test fun namesAreNotMigratedWhenPrivateFieldEscapesThroughPublicInterface() {
        val p=source("""
            private final NonNullList<String> a=NonNullList.create();
            public java.util.List<String> escape(){return a;}
        """)
        val base=Files.readString(p)
        val q=Forge1165NonNullListPass(profile()).apply(temp)
        assertEquals(1,q.refusals.size)
        assertEquals(base,Files.readString(p))
    }

    @Test fun mixedIndexedAndSafeAppendCannotPartiallyWrite() {
        val p=source("""
            private final NonNullList<String> a=NonNullList.create();
            private final NonNullList<String> b=NonNullList.create();
            void add(String s){a.add(s);}
            String fail(){return b.get(-1);}
        """)
        val base=Files.readString(p)
        val q=Forge1165NonNullListPass(profile()).apply(temp)
        assertEquals(2,q.refusals.size)
        assertEquals(0,q.acceptedMatches.size)
        assertEquals(base,Files.readString(p))
    }

    @Test fun reversedAuthenticSdkRolesAreRejectedBeforeWrite() {
        val p=source("void noOp(){}")
        val base=Files.readString(p)
        val q=Forge1165NonNullListPass(profile(swap=true)).apply(temp)
        assertEquals(1,q.errors.size)
        assertEquals(base,Files.readString(p))
    }
}

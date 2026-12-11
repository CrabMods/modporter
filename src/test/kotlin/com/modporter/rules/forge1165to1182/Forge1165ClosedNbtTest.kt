package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ClosedNbtTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.nbt.CompoundNBT"
    private val target = "net.minecraft.nbt.CompoundTag"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeClosedNbt.$it")
        }
        assumeTrue(configured.all { it != null }, "Native NBT SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165ClosedNbtPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun exactGuardAndNumericReadsRebindInTheEmittedSource() {
        val p=source("""
            java.util.UUID read(){
                CompoundNBT tag=new CompoundNBT();
                tag.putInt("count",19);
                final java.util.UUID v=new java.util.UUID(0,17);
                tag.putUniqueId("owner",v);
                if(tag.hasUniqueId("owner")){
                    return tag.getUniqueId("owner");
                }
                return null;
            }
        """)
        val base=Files.readString(p)
        val pass=Forge1165ClosedNbtPass(profile())
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(base,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        val post=Files.readString(p)
        assertTrue("new $target()" in post)
        assertTrue("tag.putInt(\"count\",19)" in post && "tag.hasUUID(\"owner\")" in post && "tag.getUUID(\"owner\")" in post)
    }

    @Test fun differentOwnerOrInterveningWritesPreventAllEdits() {
        val p=source("""
            java.util.UUID read(){
                CompoundNBT a=new CompoundNBT();
                CompoundNBT b=new CompoundNBT();
                if(a.hasUniqueId("owner")){
                    a.putInt("owner",1);
                    return b.getUniqueId("owner");
                }
                return null;
            }
        """)
        val base=Files.readString(p)
        val r=Forge1165ClosedNbtPass(profile()).apply(temp)
        assertEquals(0,r.acceptedMatches.size)
        assertTrue(r.refusals.size>=2)
        assertEquals(base,Files.readString(p))
    }

    @Test fun potentiallyNullWriteAndAnOpenSaveArgumentAreHeld() {
        val p=source("""
            void write(CompoundNBT externallySupplied,java.util.UUID nullable) {
                CompoundNBT t=new CompoundNBT();
                t.putUniqueId("owner",nullable);
                externallySupplied.putInt("size",1);
            }
        """)
        val base=Files.readString(p)
        val r=Forge1165ClosedNbtPass(profile()).apply(temp)
        assertEquals(0,r.acceptedMatches.size)
        assertTrue(r.refusals.size>=2)
        assertEquals(base,Files.readString(p))
    }

    @Test fun reversedSdkRolesDoNotAuthorizeWrites() {
        val p=source("int noWrite(){return 0;}")
        val base=Files.readString(p)
        assertEquals(1,Forge1165ClosedNbtPass(profile(swap=true)).apply(temp).errors.size)
        assertEquals(base,Files.readString(p))
    }
}

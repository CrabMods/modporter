package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedIntNbtKindsTest {
    @TempDir lateinit var root: Path

    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.intNbtKinds.source")
        val target = System.getProperty("modporter.intNbtKinds.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker, "${Forge1165ClosedNbtPass.intKindsProfile}\n$inputs\n")
        return f to Forge1165ClosedNbtPass(marker,stringsOnly=false,intKindsOnly=true).apply(project)
    }




    private fun source(body:String) = "package proof; import net.minecraft.nbt.CompoundNBT; import net.minecraftforge.common.util.Constants; public class Probe { boolean read(){$body} }"
    private val fresh="CompoundNBT tag=new CompoundNBT(); tag.putInt(\"key\",3); "

    @Test fun ownedTypeAndDiscriminatorRebindTogether() {
        val (f,r)=run("exact",source(fresh+"return tag.contains(\"key\",Constants.NBT.TAG_INT);"))
        assertEquals(1,r.changes.size)
        assertTrue(r.errors.isEmpty())
        assertTrue(r.skipped.isEmpty())
        val out=Files.readString(f)
        assertTrue(out.contains("net.minecraft.nbt.CompoundTag"))
        assertTrue(out.contains("((int) net.minecraft.nbt.Tag.TAG_INT)"))
    }

    @Test fun otherLiteralOrRoleIsNotAssumed() {
        for ((n,val_) in listOf("literal" to "3","other" to "Constants.NBT.TAG_STRING")) {
            val before=source(fresh+"return tag.contains(\"key\",$val_);")
            val (f,r)=run(n,before)
            assertTrue(r.skipped.isNotEmpty())
            assertTrue(r.changes.isEmpty())
            assertEquals(before,Files.readString(f))
        }
    }

    @Test fun crossRoleConstantRemainsAtomic() {
        val before=source(fresh+"return tag.contains(\"key\",Constants.NBT.TAG_INT) && Constants.BlockFlags.DEFAULT>0;")
        val (f,r)=run("mixed",before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun inverseRolesCannotWrite() {
        val before=source(fresh+"return tag.contains(\"key\",Constants.NBT.TAG_INT);")
        val (f,r)=run("inverse",before,reverse=true)
        assertTrue(r.errors.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }
}

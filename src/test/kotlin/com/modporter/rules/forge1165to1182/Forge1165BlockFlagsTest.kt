package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165BlockFlagsTest {
    @TempDir lateinit var root: Path

    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.blockFlags.source")
        val target = System.getProperty("modporter.blockFlags.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker, "${Forge1165NbtDiscriminatorPass.blockFlagsProfile}\n$inputs\n")
        return f to Forge1165NbtDiscriminatorPass(marker,blockFlags=true).apply(project)
    }




    private fun source(body:String) = "package proof; import net.minecraftforge.common.util.Constants; public class Probe { $body }"

    @Test fun preservesDistinctNeighborBits() {
        val before=source("int combined(){return Constants.BlockFlags.NOTIFY_NEIGHBORS | Constants.BlockFlags.UPDATE_NEIGHBORS;}")
        val (f,r)=run("exact",before)
        assertEquals(1,r.changes.size)
        assertTrue(r.errors.isEmpty())
        assertTrue(r.skipped.isEmpty())
        assertTrue(Files.readString(f).contains("((int) net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS) | ((int) net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE)"))
    }

    @Test fun evaluatedQualifierCannotWrite() {
        val before=source("Constants.BlockFlags effect(){throw new IllegalStateException();} int use(){ return effect().IS_MOVING; }")
        val (f,r)=run("effect",before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun nibbleAndMaskCohortsDoNotSilentlyMix() {
        val before=source("int use(){return Constants.BlockFlags.DEFAULT + Constants.NBT.TAG_INT;}")
        val (f,r)=run("mixed",before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun inverseRolesCannotWrite() {
        val before=source("int use(){return Constants.BlockFlags.DEFAULT;}")
        val (f,r)=run("inverse",before,reverse=true)
        assertTrue(r.errors.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }
}

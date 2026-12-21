package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativePlanePassTest {
    @TempDir lateinit var root: Path

    @Test fun orderedLoopOnlyRewritesProvenNativeUses() {
        val old=System.getenv(Forge1122NativePlanePass.SOURCE_ENV)
        val target=System.getenv(Forge1122NativePlanePass.TARGET_ENV)
        val guava=System.getenv(Forge1122NativePlanePass.SOURCE_GUAVA_ENV)
        assumeTrue(old != null && target != null && guava != null)
        val file=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(file.parent)
        val initial="""
            import java.util.function.Predicate;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            class Carrier {
                static BlockPos first(int x,int y,int z, Predicate<BlockPos> accepts) {
                    for (EnumFacing f : EnumFacing.Plane.HORIZONTAL) {
                        BlockPos candidate = new BlockPos(x,y,z).offset(f.getOpposite());
                        if (accepts.test(candidate)) return candidate;
                    }
                    return null;
                }
            }
        """.trimIndent()
        val pass=Forge1122NativePlanePass(old,target,guava,null)
        Files.writeString(file,initial)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(initial,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue("net.minecraft.util.Direction.Plane.HORIZONTAL" in Files.readString(file))
        for (before in listOf(
            initial.replace("BlockPos candidate","Object leak=f; BlockPos candidate"),
            initial.replace("int x,int y,int z,", "BlockPos p,").replace("new BlockPos(x,y,z)","p"),
            initial.replace("BlockPos candidate = new BlockPos(x,y,z).offset(f.getOpposite());", "java.util.function.Supplier<BlockPos> deferred = () -> new BlockPos(x,y,z).offset(f.getOpposite()); BlockPos candidate=deferred.get();"),
            initial.replace("class Carrier {","class Carrier {static class net{}"),
            initial.replace("Plane.HORIZONTAL","Plane.VERTICAL")
        )) {
            Files.writeString(file,before)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(before,Files.readString(file))
        }
        Files.writeString(file,initial)
        assertTrue(Forge1122NativePlanePass(old,null,guava,null).apply(root).changes.isEmpty())
        assertEquals(initial,Files.readString(file))
    }
}

package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeBlockPosOriginPassTest {
    @TempDir lateinit var root: Path
    private val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target = System.getenv(Forge1122NativeBlockPosOriginPass.TARGET_ENV)
    private val header = "import net.minecraft.util.math.BlockPos;\n"
    private fun pins() = assumeTrue(old != null && target != null)
    private fun put(raw: String): Path {
        val f = root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f, raw)
    }

    @Test fun exactNominalInitializerAssignmentIdentityAndAxis() {
        pins()
        val raw = header + """
            class Carrier {
                private BlockPos pos=BlockPos.ORIGIN;
                BlockPos f(){return BlockPos.ORIGIN;}
                void assign(){pos=BlockPos.ORIGIN;}
                boolean is(){return pos==BlockPos.ORIGIN;}
                int x(){return BlockPos.ORIGIN.getX();}
            }
        """.trimIndent()
        val file = put(raw)
        val pass = Forge1122NativeBlockPosOriginPass(old, target, null)
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(raw, Files.readString(file))
        assertEquals(1, pass.apply(root).changes.size)
        assertEquals(raw.replace("BlockPos.ORIGIN", "BlockPos.ZERO"), Files.readString(file))
    }

    @Test fun widenedValueQualifierStaticImportAndNoCheckedMemberAreHeld() {
        pins()
        val pass = Forge1122NativeBlockPosOriginPass(old, target, null)
        for (body in listOf(
            "class Carrier { Object f(){return BlockPos.ORIGIN;} }",
            "class Carrier { BlockPos p; BlockPos f(){return p.ORIGIN;} }",
            "class Carrier { BlockPos f(){return BlockPos.ORIGIN.up(0);} }",
            "import static net.minecraft.util.math.BlockPos.ORIGIN; class Carrier { BlockPos f(){return ORIGIN;} }",
            "class Carrier { static class BlockPos {static final BlockPos ORIGIN=new BlockPos();} BlockPos f(){return BlockPos.ORIGIN;} }"
        )) {
            val raw = header + body
            val f = put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw, Files.readString(f))
        }
    }

    @Test fun offAndWrongAbiCannotWrite() {
        val raw=header+"class Carrier { BlockPos f(){return BlockPos.ORIGIN;} }"
        val f=put(raw)
        assertTrue(Forge1122NativeBlockPosOriginPass(old,null,null).apply(root).changes.isEmpty())
        if(old != null) assertTrue(Forge1122NativeBlockPosOriginPass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}

package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativePositionRandomPassTest {
    @TempDir lateinit var root: Path
    private val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target = System.getenv(Forge1122NativePositionRandomPass.TARGET_ENV)
    private val header = "import net.minecraft.util.math.MathHelper; import net.minecraft.util.math.BlockPos;\n"
    private fun pins() = assumeTrue(old != null && target != null)
    private fun put(raw: String): Path {
        val f = root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f, raw)
    }

    @Test fun closedPositionProducerAndNativeGetterOrder() {
        pins()
        val raw = header + """
            class Carrier {
                BlockPos select(BlockPos p){return p;}
                long f(BlockPos p){return MathHelper.getPositionRandom(select(p));}
            }
        """.trimIndent()
        val f = put(raw)
        val pass = Forge1122NativePositionRandomPass(old, target, null)
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(raw, Files.readString(f))
        assertEquals(1, pass.apply(root).changes.size)
        val text = Files.readString(f)
        assertTrue(text.contains("modporter\$legacyPositionRandom(select(p))"))
        assertTrue(text.contains("int x = position.getX();\n        int y = position.getY();\n        int z = position.getZ();"))
        assertTrue(text.contains("(long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y"))
        assertFalse(text.contains(">>"))
    }

    @Test fun nonNominalValueQualifierAndContextDependentProducersStayUnchanged() {
        pins()
        val pass = Forge1122NativePositionRandomPass(old, target, null)
        for (body in listOf(
            "class Carrier { long f(net.minecraft.util.math.Vec3i p){return MathHelper.getPositionRandom(p);}}",
            "class Carrier { MathHelper accessor(){return null;} long f(BlockPos p){return accessor().getPositionRandom(p);} }",
            "class Carrier { java.util.function.ToLongFunction<BlockPos> ref=MathHelper::getPositionRandom; }",
            "class Carrier { static <T extends BlockPos> T select(){return null;} long f(){return MathHelper.getPositionRandom(select());} }",
            "class Carrier { long f(boolean x,BlockPos p,BlockPos q){return MathHelper.getPositionRandom(x?p:q);} }"
        )) {
            val raw=header+body
            val f=put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw, Files.readString(f))
        }
    }

    @Test fun defaultAndWrongPinLeaveOriginalSourceUntouched() {
        val raw = header + "class Carrier{long f(BlockPos p){return MathHelper.getPositionRandom(p);}}"
        val f = put(raw)
        assertTrue(Forge1122NativePositionRandomPass(old, null, null).apply(root).changes.isEmpty())
        if (old != null) assertTrue(Forge1122NativePositionRandomPass(old, old, null).apply(root).changes.isEmpty())
        assertEquals(raw, Files.readString(f))
    }
}

package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeFacingVectorPassTest {
    @TempDir lateinit var root: Path
    private val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target = System.getenv(Forge1122NativeFacingVectorPass.TARGET_ENV)
    private val header = "import net.minecraft.util.EnumFacing;\n"
    private val native = "EnumFacing.getFacingFromVector"
    private val replacement = "net.minecraft.util.Direction.getFacingFromVector"
    private fun pins() = assumeTrue(old != null && target != null)
    private fun put(raw: String): Path {
        val p = root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(p.parent)
        return Files.writeString(p, raw)
    }

    @Test fun exactSelectorAndIndex() {
        pins()
        val raw = header + """
            class Carrier {
                int select(float x, float y, float z) {
                    switch ($native(x,y,z)) {
                        case UP: return 1;
                        case DOWN: return 2;
                        default: return -1;
                    }
                }
                int index(int x, int y, int z) {return $native(x,y,z).getIndex();}
            }
        """.trimIndent()
        val file = put(raw)
        val pass = Forge1122NativeFacingVectorPass(old, target, null)
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(raw, Files.readString(file))
        assertEquals(1, pass.apply(root).changes.size)
        assertEquals(raw.removePrefix(header.trimEnd()).replace(native, replacement), Files.readString(file))
    }

    @Test fun refusingKeepsAllOriginalBytes() {
        pins()
        val pass = Forge1122NativeFacingVectorPass(old, target, null)
        for (raw in listOf(
            header + "class Carrier { Object f(float x){return $native(x,0,0);} }",
            header + "class Carrier { EnumFacing receiver(){return null;} int f(float x){return receiver().getFacingFromVector(x,0,0).getIndex();} }",
            header + "class Carrier { int i(float x){return $native(x,0,0).getIndex();} EnumFacing f(){return EnumFacing.UP;} }",
            "import static net.minecraft.util.EnumFacing.getFacingFromVector; class Carrier { int f(float x){return getFacingFromVector(x,0,0).getIndex();} }",
            "class Carrier extends Parent { int f(float x){return $native(x,0,0).getIndex();} } " +
                "class Parent { R net=new R(); static class R { M minecraft=new M(); } " +
                "static class M { U util=new U(); } static class U { D Direction=new D(); } " +
                "static class D { D getFacingFromVector(float a,float b,float c){return this;} int getIndex(){return 777;} } }"
        ).mapIndexed { ix, raw -> if (ix == 4) header + raw else raw }) {
            val file = put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw, Files.readString(file))
        }
    }

    @Test fun disabledRuleAndWrongStockPinDoNotWrite() {
        val raw = header + "class Carrier { int i(float x){return $native(x,0,0).getIndex();} }"
        val file = put(raw)
        assertTrue(Forge1122NativeFacingVectorPass(old, null, null).apply(root).changes.isEmpty())
        assertEquals(raw, Files.readString(file))
        if (old != null) {
            assertTrue(Forge1122NativeFacingVectorPass(old, old, null).apply(root).changes.isEmpty())
            assertEquals(raw, Files.readString(file))
        }
    }
}

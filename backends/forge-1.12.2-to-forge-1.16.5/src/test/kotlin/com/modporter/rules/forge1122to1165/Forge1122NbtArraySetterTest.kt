package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122NbtArraySetterTest {
    @Test fun keepsPrimitiveArrayReferenceAndRefusesNewAmbiguousOverload() {
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!abi.isNullOrBlank())
        val solver = CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(abi)), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            import net.minecraft.nbt.NBTTagCompound;
            class Arrays {
                void setIntArray(String key, int[] val) {}
                int[] fixed() { return new int[0]; }
                void test(NBTTagCompound n, int[] a, byte[] b) {
                    n.setByteArray("bytes", b);
                    n.setIntArray("named", a);
                    n.setIntArray("fixed", fixed());
                    n.setIntArray("typed-null", (int[]) null);
                    n.setIntArray("ambiguous-null", null);
                    this.setIntArray("author", a);
                    byte[] bytes = n.getByteArray("bytes");
                    int[] ints = n.getIntArray("named");
                }
            }
        """.trimIndent()).result.orElseThrow()
        val result = NbtCompoundCalls.inspect(unit)
        assertEquals(listOf("putByteArray", "putIntArray", "putIntArray", "putIntArray"), result.edits.map { it.replacement })
        assertEquals(1, result.refused.size)
        assertTrue("ambiguous-null" in result.refused.single().first.toString())
        assertTrue(result.edits.none { "author" in it.call.toString() })
    }
}

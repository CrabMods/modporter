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

class Forge1122NbtCompoundCallsTest {
    @Test fun resolvedNativeOwnerOnlyAndVoidSetterRejectsExpressionLambda() {
        val setting = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!setting.isNullOrBlank())
        val solver = CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(setting)), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            import net.minecraft.nbt.NBTTagCompound;
            class Example {
                boolean hasKey(String s) { return false; }
                NBTTagCompound getCompoundTag(String s) { return new NBTTagCompound(); }
                void setTag(String k, Object v) {}
                void work(NBTTagCompound n) {
                    n.setTag("child", new NBTTagCompound());
                    boolean a = n.hasKey("child") && n.hasKey("child", 10);
                    NBTTagCompound child = n.getCompoundTag("child");
                    n.removeTag("child");
                    this.setTag("authored", child);
                    boolean b = this.hasKey("authored");
                    NBTTagCompound c = this.getCompoundTag("authored");
                    Runnable fn = () -> n.setTag("lambda", child);
                }
            }
        """.trimIndent()).result.orElseThrow()
        val result = NbtCompoundCalls.inspect(unit)
        assertEquals(listOf("put", "contains", "contains", "getCompound", "remove"), result.edits.map { it.replacement })
        assertEquals(1, result.refused.size)
        assertTrue("ordinary expression statement" in result.refused.single().second)
        assertTrue(result.edits.none { "authored" in it.call.toString() })
    }
}

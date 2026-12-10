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

class Forge1122NbtPrimitiveNamesTest {
    @Test fun nativeTypedNamesKeepVoidLambdaAndLeaveProjectMemberAndStringAlone() {
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!abi.isNullOrBlank())
        val solver = CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(abi)), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            import net.minecraft.nbt.NBTTagCompound;
            class Example {
                void setInteger(String key, int value) {}
                int getInteger(String key) { return 42; }
                void test(NBTTagCompound n) {
                    n.setByte("byte", (byte)-128);
                    n.setShort("short", (short)-3);
                    n.setInteger("int", -42);
                    n.setLong("long", 1L);
                    n.setFloat("float", 3.25f);
                    n.setDouble("double", -94.125d);
                    n.setBoolean("bool", true);
                    int val = n.getInteger("int");
                    Object raw = n.getTag("int");
                    Object keys = n.getKeySet();
                    Runnable r = () -> n.setInteger("lambda", 1);
                    this.setInteger("authored", 1);
                    int own = this.getInteger("authored");
                    n.setString("unsupported", null);
                }
            }
        """.trimIndent()).result.orElseThrow()
        val aliases = NbtCompoundCalls.inspect(unit)
        assertTrue(aliases.refused.isEmpty(), aliases.refused.toString())
        assertEquals(listOf("putByte", "putShort", "putInt", "putLong", "putFloat", "putDouble",
            "putBoolean", "getInt", "get", "keySet", "putInt"), aliases.edits.map { it.replacement })
        assertTrue(aliases.edits.none { "authored" in it.call.toString() || "unsupported" in it.call.toString() })
    }
}

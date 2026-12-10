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

class Forge1122ResourceLocationAccessorTest {
    @Test fun rewritesOnlyExactMappedNativeOwner() {
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!abi.isNullOrBlank())
        val solver = CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(abi)), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            import net.minecraft.util.ResourceLocation;
            class Example {
                String getResourceDomain() { return "author"; }
                String getResourcePath() { return "author"; }
                String test(ResourceLocation loc) {
                    return loc.getResourceDomain() + loc.getResourcePath() + this.getResourceDomain() + this.getResourcePath();
                }
                String already(ResourceLocation loc) { return loc.getNamespace() + loc.getPath(); }
            }
        """.trimIndent()).result.orElseThrow()
        val plan = ResourceLocationAccessorCalls.inspect(unit)
        assertEquals(listOf("getNamespace", "getPath"), plan.edits.map { it.target })
        assertTrue(plan.skipped.isEmpty())
    }
}

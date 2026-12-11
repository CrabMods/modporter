package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122FreshResourceLocationAccessorsTest {
    private fun inspect(body: String): ResourceLocationAccessorCalls.Plan {
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!abi.isNullOrBlank())
        val solver = CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(abi)), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val text = "import net.minecraft.util.ResourceLocation; class Sample { " + body + " }"
        return ResourceLocationAccessorCalls.inspect(parser.parse(text).result.orElseThrow())
    }
    @Test fun freshStockLiteralAcrossBothConstructorShapes() {
        val plan = inspect("""String f() {
            return new ResourceLocation("base:path").getResourceDomain()
                + (new ResourceLocation("a_path")).getResourcePath()
                + new ResourceLocation(":abc").getResourceDomain()
                + new ResourceLocation("a","abc").getResourceDomain()
                + new ResourceLocation("","abc").getResourceDomain();
        }""")
        assertEquals(listOf("getNamespace", "getPath", "getNamespace", "getNamespace", "getNamespace"),
            plan.edits.map { it.target })
        assertTrue(plan.skipped.isEmpty())
    }
    @Test fun borrowedAndChangedConstructorContractsHoldWithoutClaimingAuthorMethods() {
        val plan = inspect("""String getResourceDomain() { return "author"; }
            String f(ResourceLocation r, String key) {
                return r.getResourceDomain() + new ResourceLocation("a:test").getResourceDomain()
                    + new ResourceLocation("Base:Test").getResourcePath()
                    + new ResourceLocation(key).getResourcePath()
                    + this.getResourceDomain();
            }""")
        assertTrue(plan.edits.isEmpty())
        assertEquals(4, plan.skipped.size)
        assertTrue(plan.skipped.first().second.contains("may override"))
    }
}

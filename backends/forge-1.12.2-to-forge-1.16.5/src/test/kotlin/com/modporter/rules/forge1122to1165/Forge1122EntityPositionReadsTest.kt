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

class Forge1122EntityPositionReadsTest {
    @Test fun onlyNativeReadsAndNotMutationOrUnrelatedFields() {
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!abi.isNullOrBlank())
        val solver = CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(abi)), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            import net.minecraft.entity.Entity;
            class Own {
                double posX;
                Entity live(Entity e) { return e; }
                double f(Entity e) {
                    double a = e.posX + live(e).posZ + this.posX;
                    e.posY = a;
                    e.posZ += 1;
                    (e.posX)++;
                    return a;
                }
            }
        """.trimIndent()).result.orElseThrow()
        val plan = Forge1122EntityPositionReads.inspect(unit)
        assertEquals(listOf("getPosX", "getPosZ"), plan.edits.map { it.target })
        assertEquals(3, plan.refused.size)
        assertTrue(plan.refused.all { "mutation" in it.second })
        Forge1122EntityPositionReads.apply(plan)
        assertTrue("e.getPosX() + live(e).getPosZ() + this.posX" in unit.toString())
        assertTrue("e.posY = a" in unit.toString())
        assertTrue("e.posZ += 1" in unit.toString())
    }
}

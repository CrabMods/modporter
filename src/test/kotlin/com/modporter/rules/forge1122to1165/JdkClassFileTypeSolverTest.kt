package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class JdkClassFileTypeSolverTest {
    @Test fun signaturesComeFromSystemModulesIncludingMemberTypes() {
        val jdk = JdkClassFileTypeSolver()
        val graph = CombinedTypeSolver(jdk)
        assertEquals("java.lang.String", graph.solveType("java.lang.String").qualifiedName)
        val entry = graph.solveType("java.util.Map.Entry")
        assertEquals("java.util.Map.Entry", entry.qualifiedName)
        assertTrue(entry.isInterface)
        assertEquals(2, entry.typeParameters.size)
        assertEquals("javax.crypto.Cipher", graph.solveType("javax.crypto.Cipher").qualifiedName)
        assertEquals("javax.xml.parsers.DocumentBuilder", graph.solveType("javax.xml.parsers.DocumentBuilder").qualifiedName)
        assertEquals("java.util.concurrent.TimeUnit", graph.solveType("java.util.concurrent.TimeUnit").asEnum().qualifiedName)
        assertThrows<IllegalArgumentException> { jdk.setParent(CombinedTypeSolver()) }
    }

    @Test fun noApplicationClasspathOrUnsafeNameFallback() {
        val jdk = JdkClassFileTypeSolver()
        for (name in listOf("com.modporter.rules.RulePackProvider", "javassist.ClassPool",
            "com.google.gson.Gson", "net.minecraft.util.ResourceLocation", "org.w3c.dom.Node",
            "jdk.internal.misc.Unsafe", "java.lang.NotAPlatformType", "java.util.Map.Unknown",
            "javax.annotation.Nullable", "java..lang.String", "java.lang../String",
            "java.lang.String.class", "java.lang.String[]", "java.lang.String\u0000")) {
            assertFalse(jdk.tryToSolveType(name).isSolved, name)
        }
    }

    @Test fun overloadedJdkCallsUseDeclaredSignaturesWithoutAHostClassLoader() {
        val graph = CombinedTypeSolver(JdkClassFileTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(graph)))
        val unit = parser.parse("""
            import java.util.List;
            class Consumer {
                String run(List<String> values, int index) {
                    return String.valueOf(index) + values.get(index).trim();
                }
            }
        """.trimIndent()).result.orElseThrow()
        val calls = unit.findAll(MethodCallExpr::class.java).associateBy { it.nameAsString }
        assertEquals("java.lang.String.valueOf(int)", calls.getValue("valueOf").resolve().qualifiedSignature)
        assertEquals("java.util.List.get(int)", calls.getValue("get").resolve().qualifiedSignature)
        assertEquals("java.lang.String.trim()", calls.getValue("trim").resolve().qualifiedSignature)
    }
}

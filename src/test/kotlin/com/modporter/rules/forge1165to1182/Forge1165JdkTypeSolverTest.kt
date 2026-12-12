package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class Forge1165JdkTypeSolverTest {
    @Test fun resolvesJdkInterfacesNestedEnumsAndGenericBoundsFromClassBytes() {
        val sdk = Forge1165JdkTypeSolver()
        assertEquals("java.lang.Object", sdk.solvedJavaLangObject.qualifiedName)
        val entry = sdk.solveType("java.util.Map.Entry")
        assertTrue(entry.isInterface)
        assertEquals("java.util.Map.Entry", entry.qualifiedName)
        assertEquals(listOf("K", "V"), entry.typeParameters.map { it.name })
        assertTrue(sdk.solveType("java.util.concurrent.Flow.Subscription").isInterface)
        assertTrue(sdk.solveType("java.time.zone.ZoneOffsetTransitionRule.TimeDefinition").isEnum)
        assertTrue(sdk.solveType("javax.lang.model.element.ElementKind").isEnum)
        assertTrue(sdk.solveType("javax.swing.plaf.metal.MetalLookAndFeel").isClass)
        val names = sdk.solveType("java.sql.Date").ancestors.map { it.qualifiedName }
        assertTrue("java.util.Date" in names)
    }

    @Test fun exactMathOverloadAndSupplierReturnStayAttributed() {
        val sdk = CombinedTypeSolver(Forge1165JdkTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(sdk)))
        val unit = parser.parse("""
            package util;
            import java.util.function.Supplier;
            class Read {
                long read(Supplier<String> p) { return Math.max(Long.parseLong(p.get()), 3L); }
            }
        """.trimIndent()).result.orElseThrow()
        val calls = unit.findAll(MethodCallExpr::class.java).associateBy { it.nameAsString }
        assertEquals("java.lang.Math.max(long, long)", calls.getValue("max").resolve().qualifiedSignature)
        assertEquals("java.lang.Long.parseLong(java.lang.String)", calls.getValue("parseLong").resolve().qualifiedSignature)
        assertEquals("java.lang.String", calls.getValue("get").calculateResolvedType().describe())
    }

    @Test fun applicationAndInternalClassesAreNeverImportedFromTheLauncher() {
        val sdk = Forge1165JdkTypeSolver()
        for (name in listOf(
            "com.modporter.rules.RulePackProvider", "com.github.javaparser.JavaParser",
            "net.minecraftforge.fml.LogicalSide", "javax.unknown.A", "jdk.internal.misc.Unsafe",
            "java.lang.String[]", "java.lang../String", "java.lang.String.class", "java/lang/Object",
        )) assertFalse(sdk.tryToSolveType(name).isSolved, name)
    }

    @Test fun solverParentsAreNotReusableAcrossClasspaths() {
        val own = Forge1165JdkTypeSolver()
        assertThrows(IllegalStateException::class.java) { own.setParent(own) }
        val combined = CombinedTypeSolver(own)
        assertSame(combined, own.root)
        assertThrows(IllegalStateException::class.java) { own.setParent(CombinedTypeSolver()) }
    }
}

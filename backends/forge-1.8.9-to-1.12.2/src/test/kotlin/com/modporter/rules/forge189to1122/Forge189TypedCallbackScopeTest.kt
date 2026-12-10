package com.modporter.rules.forge189to1122

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class Forge189TypedCallbackScopeTest {
    private fun binds(imports: String, declaration: String, expressionName: String = "use"): Boolean {
        val unit = StaticJavaParser.parse(imports + "\nclass Host { " + declaration + " }")
        val fn = unit.findFirst(MethodDeclaration::class.java).orElseThrow()
        val call = fn.findAll(MethodCallExpr::class.java).single { it.nameAsString == expressionName }
        return Forge189TypedCallbackScope.bindsNativeFormal(unit, fn, call.scope.orElse(null),
            "net.minecraft.world.World")
    }
    @Test fun admitsDirectExactNativeFormal() {
        assertEquals(true, binds("import net.minecraft.world.World;", "void run(World w) { w.use(); }"))
    }
    @Test fun rejectsAlternateNamespaceOrWildcard() {
        assertEquals(false, binds("import foreign.World;", "void run(World w) { w.use(); }"))
        assertEquals(false, binds("import net.minecraft.world.*;", "void run(World w) { w.use(); }"))
    }
    @Test fun rejectsVarargsAndAlias() {
        assertEquals(false, binds("import net.minecraft.world.World;", "void run(World... w) { w.use(); }"))
        assertEquals(false, binds("import net.minecraft.world.World;", "void run(World world) { World w = world; w.use(); }"))
    }
    @Test fun rejectsLexicallyCompetingNameEvenInsideDescendant() {
        assertEquals(false, binds("import net.minecraft.world.World;",
            "void run(World w) { class Local { void run(World w) { w.use(); } } }"))
    }
    @Test fun rejectsQualifiedMemberOrExpressionReceiver() {
        assertEquals(false, binds("import net.minecraft.world.World;", "void run(World w) { this.w.use(); }"))
        assertEquals(false, binds("import net.minecraft.world.World;", "void run(World w) { get(w).use(); }"))
    }
}

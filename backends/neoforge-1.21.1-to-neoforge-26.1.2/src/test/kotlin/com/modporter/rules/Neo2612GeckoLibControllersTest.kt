package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeckoLibControllers
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612GeckoLibControllersTest {
    @TempDir lateinit var root: Path

    private fun source(predicate: String, extraMember: String = ""): CompilationUnit {
        val gecko = root.resolve("software/bernie/geckolib/animation").createDirectories()
        for ((name, declaration) in mapOf(
            "AnimationState" to "public class AnimationState<T> {}",
            "AnimationController" to "public class AnimationController<T> {}",
            "PlayState" to "public enum PlayState { CONTINUE, STOP }"
        )) {
            gecko.resolve("$name.java").writeText("package software.bernie.geckolib.animation; $declaration")
        }
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(root))
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        return parser.parse("""
            package example;
            import software.bernie.geckolib.animation.AnimationState;
            import software.bernie.geckolib.animation.AnimationController;
            import software.bernie.geckolib.animation.PlayState;
            class Actor {
                void register() {
                    Object controller = new AnimationController<>(this, "idle", 2, this::animate);
                }
                private PlayState animate(AnimationState<Actor> state) {
                    $predicate
                    return PlayState.CONTINUE;
                }
                $extraMember
            }
        """.trimIndent()).result.orElseThrow()
    }

    @Test
    fun `the controller keeps its name timing branch and instance-bound callback`() {
        val unit = source("state.getController().setAnimation(walking ? WALK : IDLE);")
        LexicalPreservingPrinter.setup(unit)
        val edits = Neo2612GeckoLibControllers.plan(unit)
        assertEquals(2, edits.size)
        edits.forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, """new AnimationController<>("idle", 2, this::animate)""")
        assertContains(printed, "com.geckolib.animation.state.AnimationTest<Actor> state")
        assertContains(printed, "state.controller().setAnimation(walking ? WALK : IDLE)")
        assertTrue("import software.bernie.geckolib.animation.AnimationState;" !in printed)
    }

    @Test
    fun `movement reads and independent callers keep their old contract until proven`() {
        for ((predicate, extraMember) in listOf(
            "if (state.isMoving()) state.getController().setAnimation(WALK);" to "",
            "state.getController().setAnimation(IDLE);" to "void other(AnimationState<Actor> state) { animate(state); }"
        )) {
            val unit = source(predicate, extraMember)
            val original = unit.toString()
            assertTrue(Neo2612GeckoLibControllers.plan(unit).isEmpty())
            assertEquals(original, unit.toString())
        }
    }
}

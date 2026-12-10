package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612RenderShapeQueriesTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, text: String) =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    @Test fun `rewrites BlockState getRenderShape comparisons and emits server-safe LegacyBlockRenderShapes`() {
        val input = temp.resolve("input").createDirectories()
        val api = temp.resolve("api")
        put(input, "gradle.properties", "mod_id=example\n")
        val definitions = mapOf(
            "net/minecraft/world/level/block/RenderShape.java" to """
                package net.minecraft.world.level.block;
                public enum RenderShape { INVISIBLE, MODEL, ENTITYBLOCK_ANIMATED }
            """,
            "net/minecraft/world/level/block/Block.java" to """
                package net.minecraft.world.level.block;
                import net.minecraft.world.level.block.state.BlockState;
                public class Block {
                    protected RenderShape getRenderShape(BlockState state) { return RenderShape.MODEL; }
                }
            """,
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
                package net.minecraft.world.level.block.state;
                import net.minecraft.world.level.block.RenderShape;
                public abstract class BlockBehaviour {
                    public static abstract class BlockStateBase {
                        public RenderShape getRenderShape() { return RenderShape.MODEL; }
                    }
                }
            """,
            "net/minecraft/world/level/block/state/BlockState.java" to """
                package net.minecraft.world.level.block.state;
                public class BlockState extends BlockBehaviour.BlockStateBase {}
            """
        )
        definitions.forEach { (rel, text) -> put(api, rel, text) }

        val customBlock = put(input, "src/main/java/example/CustomBlock.java", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.RenderShape;
            import net.minecraft.world.level.block.state.BlockState;
            public class CustomBlock extends Block {
                @Override
                protected RenderShape getRenderShape(BlockState state) {
                    return RenderShape.ENTITYBLOCK_ANIMATED;
                }
            }
        """)
        val menu = put(input, "src/main/java/example/MenuCheck.java", """
            package example;
            import net.minecraft.world.level.block.RenderShape;
            import net.minecraft.world.level.block.state.BlockState;
            public class MenuCheck {
                public boolean check(BlockState state) {
                    boolean model = state.getRenderShape() == RenderShape.MODEL;
                    boolean visible = state.getRenderShape() != RenderShape.INVISIBLE;
                    boolean anim = state.getRenderShape() == RenderShape.ENTITYBLOCK_ANIMATED;
                    return model && visible && anim;
                }
            }
        """)

        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(input.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(input)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val menuText = menu.readText()
        assertFalse(menuText.contains("import net.minecraft.world.level.block.RenderShape;"), menuText)
        assertContains(menuText, "com.modporter.generated.example.v2612.block.LegacyBlockRenderShapes.is(state, \"MODEL\")")
        assertContains(menuText, "!com.modporter.generated.example.v2612.block.LegacyBlockRenderShapes.is(state, \"INVISIBLE\")")
        assertContains(menuText, "com.modporter.generated.example.v2612.block.LegacyBlockRenderShapes.is(state, \"ENTITYBLOCK_ANIMATED\")")

        val customText = customBlock.readText()
        assertContains(customText, "return net.minecraft.world.level.block.RenderShape.MODEL;")

        val helper = input.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyBlockRenderShapes.java").readText()
        assertContains(helper, "\"minecraft:chest\", \"ENTITYBLOCK_ANIMATED\"")
        assertContains(helper, "\"example.CustomBlock\"")
        assertFalse(helper.contains("net.minecraft.client."), helper)
    }
}

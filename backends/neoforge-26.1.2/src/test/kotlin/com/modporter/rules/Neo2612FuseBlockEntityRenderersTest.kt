package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612FuseBlockEntityRenderers
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612FuseBlockEntityRenderersTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    private fun api(root: Path) {
        val files = mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to """
                package com.mojang.blaze3d.vertex;
                public class PoseStack { public void pushPose() {} public void popPose() {} public void translate(double x,double y,double z) {} public void scale(float x,float y,float z) {} public void mulPose(Object q) {} }
            """,
            "com/mojang/math/Axis.java" to "package com.mojang.math; public class Axis { public static final Axis YP = new Axis(); public Object rotationDegrees(float v) { return null; } }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/client/renderer/block/BlockRenderDispatcher.java" to "package net.minecraft.client.renderer.block; public class BlockRenderDispatcher {}",
            "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to """
                package net.minecraft.client.renderer.entity;
                public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                    public static class Context { public net.minecraft.client.renderer.block.BlockRenderDispatcher getBlockRenderDispatcher() { return null; } }
                }
            """,
            "net/minecraft/client/renderer/entity/EntityRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                public abstract class EntityRenderer<T extends net.minecraft.world.entity.Entity> {
                    protected float shadowRadius;
                    protected EntityRenderer(EntityRendererProvider.Context context) {}
                    public void render(T entity,float yaw,float partial,com.mojang.blaze3d.vertex.PoseStack pose,net.minecraft.client.renderer.MultiBufferSource buffers,int light) {}
                    public abstract net.minecraft.resources.ResourceLocation getTextureLocation(T entity);
                }
            """,
            "net/minecraft/client/renderer/entity/TntMinecartRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                public final class TntMinecartRenderer {
                    public static void renderWhiteSolidBlock(net.minecraft.client.renderer.block.BlockRenderDispatcher renderer,
                        net.minecraft.world.level.block.state.BlockState state, com.mojang.blaze3d.vertex.PoseStack pose,
                        net.minecraft.client.renderer.MultiBufferSource buffers, int light, boolean white) {}
                }
            """,
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public final class Mth { public static float clamp(float v,float a,float b) { return v; } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/item/PrimedTnt.java" to "package net.minecraft.world.entity.item; public class PrimedTnt extends net.minecraft.world.entity.Entity { public int getFuse() { return 0; } }",
            "net/minecraft/world/inventory/InventoryMenu.java" to "package net.minecraft.world.inventory; public final class InventoryMenu { public static final net.minecraft.resources.ResourceLocation BLOCK_ATLAS = null; }",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block { public net.minecraft.world.level.block.state.BlockState defaultBlockState() { return null; } }",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/neoforged/neoforge/registries/DeferredHolder.java" to "package net.neoforged.neoforge.registries; public class DeferredHolder<T,U> { public U get() { return null; } }"
        )
        files.forEach { (name, text) -> put(root, name, text) }
    }

    private fun source(root: Path, badFuse: Boolean = false): Path {
        put(root, "com/starmeow/smc/entities/PrimedBroccoliBomb.java", "package com.starmeow.smc.entities; public class PrimedBroccoliBomb extends net.minecraft.world.entity.item.PrimedTnt {}")
        put(root, "com/starmeow/smc/init/BlockRegistry.java", """
            package com.starmeow.smc.init;
            public final class BlockRegistry {
                public static final net.neoforged.neoforge.registries.DeferredHolder<net.minecraft.world.level.block.Block, net.minecraft.world.level.block.Block> BROCCOLI_NUKE = null;
            }
        """)
        return put(root, "com/starmeow/smc/client/renderer/BroccoliBombRenderer.java", """
            package com.starmeow.smc.client.renderer;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Axis;
            import com.starmeow.smc.entities.PrimedBroccoliBomb;
            import com.starmeow.smc.init.BlockRegistry;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.TntMinecartRenderer;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.util.Mth;
            import net.minecraft.world.inventory.InventoryMenu;
            public class BroccoliBombRenderer extends EntityRenderer<PrimedBroccoliBomb> {
                private final BlockRenderDispatcher blockRenderer;
                public BroccoliBombRenderer(EntityRendererProvider.Context context) {
                    super(context); this.shadowRadius = 0.5F; this.blockRenderer = context.getBlockRenderDispatcher();
                }
                public void render(PrimedBroccoliBomb entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
                    pose.pushPose(); pose.translate(0.0F, 0.5F, 0.0F);
                    ${if (badFuse) "float fuse = entity.getFuse();" else "int fuse = entity.getFuse();"} // preserve the raw fuse for scale and blink
                    if ((float)fuse - partialTick + 1.0F < 10.0F) {
                        float pulse = 1.0F - ((float)fuse - partialTick + 1.0F) / 10.0F;
                        pulse = Mth.clamp(pulse, 0.0F, 1.0F); pulse *= pulse; pulse *= pulse;
                        float scale = 1.0F + pulse * 0.3F; pose.scale(scale, scale, scale);
                    }
                    pose.mulPose(Axis.YP.rotationDegrees(-90.0F)); pose.translate(-0.5F, -0.5F, 0.5F); pose.mulPose(Axis.YP.rotationDegrees(90.0F));
                    // preserve the registered broccoli model and integer blink predicate
                    TntMinecartRenderer.renderWhiteSolidBlock(this.blockRenderer, BlockRegistry.BROCCOLI_NUKE.get().defaultBlockState(), pose, buffers, light, fuse / 5 % 2 == 0);
                    pose.popPose(); super.render(entity, yaw, partialTick, pose, buffers, light);
                }
                public ResourceLocation getTextureLocation(PrimedBroccoliBomb entity) { return InventoryMenu.BLOCK_ATLAS; }
            }
        """)
    }

    internal data class Fixture(val project: Path, val parser: JavaParser, val source: Path, val solver: CombinedTypeSolver)

    internal fun fixture(name: String, badFuse: Boolean = false): Fixture {
        val project = temp.resolve(name)
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"example\"\n")
        val sources = project.resolve("src/main/java")
        val api = project.resolve("api")
        api(api)
        val source = source(sources, badFuse)
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(sources), JavaParserTypeSolver(api))
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setSymbolResolver(JavaSymbolSolver(solver))
        return Fixture(project, JavaParser(configuration), source, solver)
    }
    @Test fun `bound fuse and block nodes move into extraction and printed source reparses`() {
        val fixture = fixture("moves")
        val parsed = fixture.parser.parse(fixture.source)
        assertTrue(parsed.isSuccessful, parsed.problems.joinToString())
        val unit = parsed.result.orElseThrow()
        LexicalPreservingPrinter.setup(unit)
        val rawFuse = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getFuse" }
        val blockState = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "defaultBlockState" }
        val helper = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "renderWhiteSolidBlock" }
        val blinkFuse = helper.getArgument(5).findAll(NameExpr::class.java).single { it.nameAsString == "fuse" }
        val resolvedFuse = blinkFuse.resolve().toAst().orElseThrow()
        assertTrue(resolvedFuse is VariableDeclarationExpr, resolvedFuse.javaClass.name)
        val fuseDeclaration = resolvedFuse as VariableDeclarationExpr
        assertSame(
            unit.findAll(VariableDeclarator::class.java).single { it.nameAsString == "fuse" },
            fuseDeclaration.variables.single { it.nameAsString == "fuse" }
        )
        val registeredBlock = blockState.findAll(FieldAccessExpr::class.java).single { it.nameAsString == "BROCCOLI_NUKE" }
        val resolvedBlock = registeredBlock.resolve().toAst().orElseThrow()
        assertTrue(resolvedBlock is FieldDeclaration, resolvedBlock.javaClass.name)
        val blockDeclaration = resolvedBlock as FieldDeclaration
        assertEquals("BROCCOLI_NUKE", blockDeclaration.variables.single().nameAsString)
        assertTrue(blockDeclaration.isStatic && blockDeclaration.isFinal)
        val getter = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getBlockRenderDispatcher" }
        val field = unit.findAll(VariableDeclarator::class.java).single { it.nameAsString == "blockRenderer" }
        val render = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "render" && it.parameters.size == 6 }
        val statements = render.body.orElseThrow().statements.toList()
        val scale = render.findAll(MethodCallExpr::class.java).single { it.nameAsString == "scale" }
        val baseRender = render.findAll(MethodCallExpr::class.java).single { it.nameAsString == "render" && it.scope.orElse(null) is SuperExpr }
        val poseArgument = helper.getArgument(2)
        val lightArgument = helper.getArgument(4)
        val whiteArgument = helper.getArgument(5)

        val rule = Neo2612FuseBlockEntityRenderers(fixture.project, listOf(unit), fixture.solver)
        assertTrue(rule.used)
        rule.plan(unit).forEach { it() }
        assertSame(field, unit.findAll(VariableDeclarator::class.java).single { it.nameAsString == "blockRenderer" })
        assertEquals("BlockModelResolver", field.type.asClassOrInterfaceType().nameAsString)
        assertSame(getter, unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getBlockModelResolver" })
        rule.late(unit).forEach { it() }

        val extraction = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "modporterExtractRenderState" }
        val submission = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "modporterSubmitRenderState" }
        assertSame(render, submission)
        assertEquals(statements.size, submission.body.orElseThrow().statements.size)
        statements.zip(submission.body.orElseThrow().statements).forEach { (before, after) -> assertSame(before, after) }
        assertSame(scale, submission.findAll(MethodCallExpr::class.java).single { it.nameAsString == "scale" })
        assertSame(baseRender, submission.findAll(MethodCallExpr::class.java).single { it.nameAsString == "render" && it.scope.orElse(null) is SuperExpr })
        assertSame(rawFuse, extraction.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getFuse" })
        assertSame(blockState, extraction.findAll(MethodCallExpr::class.java).single { it.nameAsString == "defaultBlockState" })
        assertSame(helper, submission.findAll(MethodCallExpr::class.java).single { it.nameAsString == "submitWhiteSolidBlock" })
        assertSame(poseArgument, helper.getArgument(1))
        assertSame(lightArgument, helper.getArgument(3))
        assertSame(whiteArgument, helper.getArgument(4))
        assertTrue(submission.findAll(MethodCallExpr::class.java).none { it.nameAsString == "getFuse" })
        assertTrue(extraction.toString().contains("modporterState.modporterRawFuse = entity.getFuse()"), extraction.toString())
        assertTrue(extraction.toString().contains("this.blockRenderer.update"), extraction.toString())
        assertTrue(extraction.toString().contains("BlockRegistry.BROCCOLI_NUKE.get().defaultBlockState()"), extraction.toString())
        assertTrue(submission.toString().contains("int fuse = modporterState.modporterRawFuse"), submission.toString())
        assertTrue(submission.toString().contains("fuse / 5 % 2 == 0"), submission.toString())
        assertTrue(submission.toString().contains("modporterState.modporterFuseBlockModel"), submission.toString())
        assertTrue(submission.toString().contains("modporterState.outlineColor"), submission.toString())

        val targetParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val printed = com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
            .restoreLostComments(unit, LexicalPreservingPrinter.print(unit), targetParser).first
        com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource.verify(unit, printed, targetParser)
        val reparsed = targetParser.parse(printed)
        assertTrue(reparsed.isSuccessful, reparsed.problems.joinToString("\n") + "\n" + printed)
        assertTrue(printed.contains("import net.minecraft.client.renderer.block.BlockModelResolver;"), printed)
        assertTrue(printed.contains("private final BlockModelResolver blockRenderer;"), printed)
        assertTrue(!printed.contains("private final BlockRenderDispatcher blockRenderer;"), printed)
        assertTrue(printed.contains("TntMinecartRenderer.submitWhiteSolidBlock"), printed)
        assertTrue(printed.contains("super.render(entity, yaw, partialTick, pose, buffers, light);"), printed)
        assertTrue(printed.contains("// preserve the raw fuse for scale and blink"), printed)
        assertTrue(printed.contains("// preserve the registered broccoli model and integer blink predicate"), printed)
        assertTrue(rule.generated().isEmpty())
        assertEquals(1, rule.notes { "src/main/java/BroccoliBombRenderer.java" }.size)
    }

    @Test fun `float fuse local is refused instead of accepting a type rename`() {
        val fixture = fixture("bad-fuse", badFuse = true)
        val unit = fixture.parser.parse(fixture.source).result.orElseThrow()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612FuseBlockEntityRenderers(fixture.project, listOf(unit), fixture.solver)
        }
        assertTrue(failure.message.orEmpty().contains("int local initialized"), failure.message)
    }

    @Test fun `non-source fuse flash arithmetic is refused`() {
        val fixture = fixture("bad-blink")
        fixture.source.writeText(fixture.source.readText().replace("fuse / 5 % 2 == 0", "fuse / 4 % 2 == 0"))
        val unit = fixture.parser.parse(fixture.source).result.orElseThrow()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612FuseBlockEntityRenderers(fixture.project, listOf(unit), fixture.solver)
        }
        assertTrue(failure.message.orEmpty().contains("must be exactly"), failure.message)
    }

    @Test fun `patched shared renderer template calls both hooks and keeps the model optional`() {
        val resource = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEntityRenderer.java.template"))
            .bufferedReader().use { it.readText() }
        assertTrue(resource.contains("protected void modporterExtractRenderState"), resource)
        assertTrue(resource.contains("protected void modporterSubmitRenderState"), resource)
        assertTrue(resource.contains("this.modporterExtractRenderState(entity, state, partialTicks);"), resource)
        assertTrue(resource.contains("this.modporterSubmitRenderState(entity, state.entityYaw, state.partialTick"), resource)
        assertTrue(resource.contains("public int modporterRawFuse;"), resource)
        assertTrue(resource.contains("public @Nullable BlockModelRenderState modporterFuseBlockModel;"), resource)
    }
}

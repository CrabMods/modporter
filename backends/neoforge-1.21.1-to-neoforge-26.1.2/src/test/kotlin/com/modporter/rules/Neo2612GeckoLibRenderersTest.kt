package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeckoLibAssets
import com.modporter.rules.neoforge1211to2612.Neo2612GeckoLibRenderers
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class Neo2612GeckoLibRenderersTest {
    @TempDir lateinit var root: Path

    private fun write(file: Path, text: String): Path = file.also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    @Test
    fun `resource lookups switch to render states only when they do not read the live entity`() {
        val api = root.resolve("api").createDirectories()
        write(api.resolve("net/minecraft/resources/ResourceLocation.java"),
            "package net.minecraft.resources; public class ResourceLocation {}")
        write(api.resolve("software/bernie/geckolib/renderer/GeoEntityRenderer.java"),
            "package software.bernie.geckolib.renderer; public class GeoEntityRenderer<T> {}")
        write(api.resolve("software/bernie/geckolib/model/GeoModel.java"), """
            package software.bernie.geckolib.model;
            import net.minecraft.resources.ResourceLocation;
            public abstract class GeoModel<T> {
                public abstract ResourceLocation getModelResource(T value);
                public abstract ResourceLocation getTextureResource(T value);
                public abstract ResourceLocation getAnimationResource(T value);
            }
        """)
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(api))
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            package example;
            import net.minecraft.resources.ResourceLocation;
            import software.bernie.geckolib.model.GeoModel;
            import software.bernie.geckolib.renderer.GeoEntityRenderer;
            class Renderer<T> extends GeoEntityRenderer<T> {}
            class Model extends GeoModel<String> {
                private ResourceLocation resource(String value) { return null; }
                @Override public ResourceLocation getModelResource(String value) { return resource("geo/item.geo.json"); }
                @Override public ResourceLocation getTextureResource(String value) { return resource(value); }
                @Override public ResourceLocation getAnimationResource(String modporterPath) { return resource(modporterPath); }
            }
        """.trimIndent()).result.orElseThrow()
        LexicalPreservingPrinter.setup(unit)
        Neo2612GeckoLibRenderers.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "com.geckolib.renderer.GeoEntityRenderer<T, net.minecraft.client.renderer.entity.state.EntityRenderState>")
        assertContains(printed, "getModelResource(com.geckolib.renderer.base.GeoRenderState value)")
        assertContains(printed, "getTextureResource(String value) { return resource(value); }")
        assertContains(printed, "getAnimationResource(String modporterPath)")
        val reparsed = parser.parse(printed).result.orElseThrow()
        val animationGetter = reparsed.getClassByName("Model").orElseThrow()
            .getMethodsByName("getAnimationResource").single()
        val withPath = animationGetter.findAll(MethodCallExpr::class.java).single { it.nameAsString == "withPath" }
        assertEquals("resource(modporterPath)", withPath.scope.orElseThrow().toString())
        val pathMapper = withPath.getArgument(0) as LambdaExpr
        assertEquals("modporterPathValue", pathMapper.parameters.single().nameAsString)
        assertContains(pathMapper.body.toString(), """modporterPathValue.startsWith("animations/")""")
    }

    @Test
    fun `legacy render offsets are captured per entity render state`() {
        val api = root.resolve("api").createDirectories()
        write(api.resolve("net/minecraft/world/phys/Vec3.java"), """
            package net.minecraft.world.phys;
            public class Vec3 { public static final Vec3 ZERO = new Vec3(); }
        """)
        write(api.resolve("net/minecraft/client/renderer/entity/EntityRenderer.java"), """
            package net.minecraft.client.renderer.entity;
            import net.minecraft.world.phys.Vec3;
            public class EntityRenderer<T> {
                public Vec3 getRenderOffset(T value, float tick) { return Vec3.ZERO; }
            }
        """)
        write(api.resolve("software/bernie/geckolib/renderer/GeoEntityRenderer.java"), """
            package software.bernie.geckolib.renderer;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            public class GeoEntityRenderer<T> extends EntityRenderer<T> {}
        """)
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(api))
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            package example;
            import software.bernie.geckolib.renderer.GeoEntityRenderer;
            import net.minecraft.world.phys.Vec3;
            class Fish { boolean swimming() { return true; } }
            class Renderer<T extends Fish> extends GeoEntityRenderer<T> {
                static final Vec3 SWIMMING_OFFSET = new Vec3();
                @Override public Vec3 getRenderOffset(T value, float tick) {
                    if (value.swimming()) return SWIMMING_OFFSET;
                    return super.getRenderOffset(value, tick);
                }
            }
        """.trimIndent()).result.orElseThrow()
        LexicalPreservingPrinter.setup(unit)
        Neo2612GeckoLibRenderers.plan(unit).forEach { it() }
        val rewritten = parser.parse(LexicalPreservingPrinter.print(unit)).result.orElseThrow()
            .getClassByName("Renderer").orElseThrow()
        val legacy = rewritten.getMethodsByName("modporterLegacyRenderOffset").single()
        assertContains(legacy.toString(), "if (value.swimming())")
        assertContains(legacy.toString(), "return net.minecraft.world.phys.Vec3.ZERO;")
        assertFalse(legacy.toString().contains("@Override"))
        val capture = rewritten.getMethodsByName("extractRenderState").single()
        assertContains(capture.toString(), "super.extractRenderState(entity, state, partialTick);")
        assertContains(capture.toString(), "addGeckolibData(MODPORTER_LEGACY_RENDER_OFFSET, modporterLegacyRenderOffset(entity, partialTick))")
        val getter = rewritten.getMethodsByName("getRenderOffset").single()
        assertEquals(1, getter.parameters.size)
        assertContains(getter.toString(), "getOrDefaultGeckolibData(MODPORTER_LEGACY_RENDER_OFFSET")
    }

    @Test
    fun `legacy assets plan byte-preserving moves and reject duplicate target cache ids`() {
        val main = root.resolve("main")
        val generated = root.resolve("generated")
        val model = write(main.resolve("assets/example/geo/entity/sample.geo.json"), """{"minecraft:geometry":[]}""")
        val animation = write(main.resolve("assets/example/animations/entity/sample.animation.json"), """{"animations":{}}""")
        val unrelated = write(main.resolve("assets/example/geo/unrelated.geo.json"), """{"data":{}}""")

        assertEquals(mapOf(
            model to main.resolve("assets/example/geckolib/models/entity/sample.geo.json"),
            animation to main.resolve("assets/example/geckolib/animations/entity/sample.animation.json")
        ), Neo2612GeckoLibAssets.plan(listOf(main, generated)))
        assertFalse(unrelated in Neo2612GeckoLibAssets.plan(listOf(main)))

        write(generated.resolve("assets/example/geckolib/models/entity/sample.json"), """{"minecraft:geometry":[]}""")
        assertFailsWith<IllegalArgumentException> { Neo2612GeckoLibAssets.plan(listOf(main, generated)) }
    }
}

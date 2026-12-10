package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.transforms.build.BuildSystemPass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyFluidTint
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612LegacyFluidTintTest {
    @TempDir lateinit var temp: Path
    private val pkg = "com.modporter.generated.example.compat"
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun project(name: String) = temp.resolve(name).createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }

    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite {}",
            "net/minecraft/client/renderer/texture/TextureAtlas.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlas { public static final net.minecraft.resources.ResourceLocation LOCATION_BLOCKS = new net.minecraft.resources.ResourceLocation(); }",
            "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid {}",
            "net/neoforged/neoforge/fluids/FluidStack.java" to """
                package net.neoforged.neoforge.fluids;
                public class FluidStack {
                    public final int tint; private final boolean empty;
                    public FluidStack(int tint, boolean empty) { this.tint=tint; this.empty=empty; }
                    public boolean isEmpty() { return empty; }
                    public net.minecraft.world.level.material.Fluid getFluid() { return new net.minecraft.world.level.material.Fluid(); }
                }
            """,
            "net/neoforged/neoforge/client/extensions/common/IClientFluidTypeExtensions.java" to """
                package net.neoforged.neoforge.client.extensions.common;
                public interface IClientFluidTypeExtensions {
                    static IClientFluidTypeExtensions of(net.minecraft.world.level.material.Fluid fluid) { return new IClientFluidTypeExtensions() {}; }
                    default net.minecraft.resources.ResourceLocation getStillTexture(net.neoforged.neoforge.fluids.FluidStack stack) { return new net.minecraft.resources.ResourceLocation(); }
                    default int getTintColor(net.neoforged.neoforge.fluids.FluidStack stack) { return stack.tint; }
                }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    public static Minecraft getInstance() { return new Minecraft(); }
                    public java.util.function.Function<net.minecraft.resources.ResourceLocation, net.minecraft.client.renderer.texture.TextureAtlasSprite> getTextureAtlas(net.minecraft.resources.ResourceLocation atlas) {
                        return texture -> new net.minecraft.client.renderer.texture.TextureAtlasSprite();
                    }
                }
            """,
            "net/minecraft/client/renderer/RenderPipelines.java" to "package net.minecraft.client.renderer; public class RenderPipelines { public static final Object GUI_TEXTURED = new Object(); }",
            "net/minecraft/client/gui/GuiGraphics.java" to gui(true)
        ).forEach { (path, text) -> put(api, path, text) }
    }

    private fun gui(legacy: Boolean) = """
        package net.minecraft.client.gui;
        import net.minecraft.client.renderer.texture.TextureAtlasSprite;
        public class GuiGraphics {
            public int color = -1;
            public final java.util.List<String> draws = new java.util.ArrayList<>();
            private void record(int x, int y, int w, int h, int tint) { draws.add(x+":"+y+":"+w+":"+h+":"+Integer.toHexString(tint)); }
            ${if (legacy) """
                public void setColor(float r,float g,float b,float a) { color=(Math.round(a*255)<<24)|(Math.round(r*255)<<16)|(Math.round(g*255)<<8)|Math.round(b*255); }
                public void blit(int x,int y,int z,int w,int h,TextureAtlasSprite sprite) { if(z!=0) throw new AssertionError("z"); record(x,y,w,h,color); }
            """ else """
                public void blitSprite(Object pipeline,TextureAtlasSprite sprite,int x,int y,int w,int h,int tint) { record(x,y,w,h,tint); }
            """}
        }
    """

    private fun traces(source: Path, api: Path, name: String): List<String> {
        val classes = temp.resolve(name).createDirectories()
        val files = listOf(source.resolve("src/main/java"), api).flatMap { dir -> Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val out = java.io.ByteArrayOutputStream()
        val args = listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, out, out, *args.toTypedArray()), out.toString("UTF-8"))
        return java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            val probe = loader.loadClass("example.Probe").getMethod("trace", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            buildList {
                for (alpha in 0..255) for (rgb in listOf(0x000000, 0x123456, 0xabcdef, 0xffffff)) {
                    val tint = (alpha shl 24) or rgb
                    for ((width, height) in listOf(16 to 16, 31 to 29, 3 to 17, 0 to 5, -1 to 3)) {
                        add(probe.invoke(null, tint, width, height, false, false) as String)
                    }
                }
                add(probe.invoke(null, 0x123456, 16, 16, true, false) as String)
                add(probe.invoke(null, 0x123456, 16, 16, false, true) as String)
            }
        }
    }

    @Test fun `canonical fluid renderer keeps tile coordinates dimensions every alpha and RGB tint in compiled output`() {
        val source = project("trace")
        val file = put(source, "src/main/java/${pkg.replace('.', '/')}/RenderUtils.java", BuildSystemPass.legacyRenderUtilsShim(pkg))
        put(source, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static String trace(int tint, int width, int height, boolean empty, boolean nullGui) {
                    var gui = new net.minecraft.client.gui.GuiGraphics();
                    $pkg.RenderUtils.renderFluidStack(nullGui ? null : gui, 7, 11, width, height, 0.0F,
                        new net.neoforged.neoforge.fluids.FluidStack(tint, empty));
                    return gui.draws.toString()+"|"+gui.color;
                }
            }
        """)
        val stubs = api()
        val before = traces(source, stubs, "before")
        val unit = StaticJavaParser.parse(file.readText())
        LexicalPreservingPrinter.setup(unit)
        val planned = Neo2612LegacyFluidTint.plan(source, unit)
        // The API delta carries the same full-sprite UVs and proves z=0; this unit test isolates the tint addition.
        val draw = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "blit" }
        val args = draw.arguments.toList()
        draw.setName("blitSprite").setArguments(NodeList<Expression>(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED"),
            args[5], args[0], args[1], args[3], args[4]))
        unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "setColor" && it.getArgument(0).toString() == "1.0F" }.parentNode.orElseThrow().remove()
        planned.forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        StaticJavaParser.parse(printed)
        assertFalse(printed.contains("setColor"), printed)
        assertFalse(printed.contains("zOffset"), printed)
        assertFalse(printed.contains("float alpha"), printed)
        file.writeText(printed)
        put(stubs, "net/minecraft/client/gui/GuiGraphics.java", gui(false))
        assertEquals(before, traces(source, stubs, "after"))
    }

    private fun migrate(source: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `integrated output carries tint once and an altered shim refuses all writes`() {
        val stubs = api()
        for (altered in listOf(false, true)) {
            val source = project("integrated-$altered")
            val original = BuildSystemPass.legacyRenderUtilsShim(pkg)
            val file = put(source, "src/main/java/${pkg.replace('.', '/')}/RenderUtils.java", if (altered) original.replace("alpha = 1.0F", "alpha = 0.5F") else original)
            put(source, "src/main/java/example/Caller.java", """
                package example;
                class Caller {
                    void draw(net.minecraft.client.gui.GuiGraphics gui, net.neoforged.neoforge.fluids.FluidStack fluid) {
                        $pkg.RenderUtils.renderFluidStack(gui, 7, 11, 31, 29, 0.0F, fluid);
                    }
                }
            """)
            val before = file.readText()
            val result = migrate(source, stubs)
            if (altered) {
                assertTrue(result.errors.any { "unchanged canonical" in it }, result.errors.joinToString())
                assertEquals(before, file.readText())
            } else {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                val text = file.readText()
                assertFalse(text.contains("setColor"), text)
                assertTrue(text.contains("GuiGraphicsExtractor guiGraphics"), text)
                assertTrue(text.contains("drawWidth, drawHeight, tint)"), text)
                StaticJavaParser.parse(text)
            }
        }
    }
}

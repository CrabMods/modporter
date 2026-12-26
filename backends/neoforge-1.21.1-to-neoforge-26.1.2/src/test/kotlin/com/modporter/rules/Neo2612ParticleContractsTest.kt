package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ParticleContracts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ParticleContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }
    private val leaf = """
        package example;
        import net.minecraft.client.multiplayer.ClientLevel;
        import net.minecraft.client.particle.*;
        import net.minecraft.core.particles.SimpleParticleType;
        import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
        public class Leaf extends TextureSheetParticle {
            public static int creations;
            public Leaf(ClientLevel level, double x, double y, double z, double xs, double ys, double zs) {
                super(level, x, y, z, xs, ys, zs);
                creations++; this.yd -= 0.01; this.quadSize = 0.4F;
            }
            @Override public void tick() { this.xo = this.x; this.yo = this.y; this.zo = this.z; move(xd, yd, zd); this.yd -= 0.003; }
            @Override public ParticleRenderType getRenderType() { return ParticleRenderType.PARTICLE_SHEET_OPAQUE; }
            public static void register(RegisterParticleProvidersEvent event, SimpleParticleType type) { event.registerSpriteSet(type, Factory::new); }
            public static class Factory implements ParticleProvider<SimpleParticleType> {
                final SpriteSet sprites;
                public Factory(SpriteSet sprites) { this.sprites = sprites; }
                @Override public Particle createParticle(SimpleParticleType type, ClientLevel level, double x, double y, double z, double xs, double ys, double zs) {
                    if (x < 0) return null;
                    Leaf particle = new Leaf(level, x, y, z, xs, ys, zs);
                    particle.pickSprite(sprites);
                    return particle;
                }
            }
        }
        class Holder {
            TextureSheetParticle particle;
            boolean accepts(Particle particle) { return particle instanceof TextureSheetParticle; }
            static int receiverReads;
            static final net.minecraft.world.level.Level WORLD = new net.minecraft.world.level.Level();
            static net.minecraft.world.level.Level level() { receiverReads++; return WORLD; }
            int sample() { return level().random.nextInt(16); }
        }
    """.trimIndent()

    private val particleBase = """
        package net.minecraft.client.particle;
        import net.minecraft.client.multiplayer.ClientLevel;
        public abstract class Particle {
            protected final net.minecraft.util.RandomSource random = new net.minecraft.util.RandomSource();
            protected double x,y,z,xo,yo,zo,xd,yd,zd;
            protected Particle(ClientLevel level,double x,double y,double z) { this.x=x;this.y=y;this.z=z;random.nextFloat(); }
            protected Particle(ClientLevel level,double x,double y,double z,double xs,double ys,double zs) { this(level,x,y,z); throw new AssertionError("native velocity constructor consumed the sprite RNG"); }
            public void move(double x,double y,double z) { this.x+=x;this.y+=y;this.z+=z; }
            public void tick() {}
            PARTICLE_METHOD
        }
    """.trimIndent()

    private fun fixture(name: String, text: String = leaf): Pair<Path, Path> {
        val root = temp.resolve(name).createDirectories(); val api = temp.resolve("api")
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Leaf.java", text)
        mapOf(
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel {}",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level {
                    public final net.minecraft.util.RandomSource random = new net.minecraft.util.RandomSource();
                    public int accessorReads;
                    public net.minecraft.util.RandomSource getRandom() { accessorReads++; return random; }
                }
            """,
            "net/minecraft/util/RandomSource.java" to """
                package net.minecraft.util; public class RandomSource {
                    public int floatReads, intReads;
                    public float nextFloat() { floatReads++; return 0.25F; }
                    public int nextInt(int bound) { return ++intReads; }
                }
            """,
            "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite { public final int id; public TextureAtlasSprite(int id) { this.id=id; } }",
            "net/minecraft/core/particles/ParticleOptions.java" to "package net.minecraft.core.particles; public interface ParticleOptions {}",
            "net/minecraft/core/particles/ParticleType.java" to "package net.minecraft.core.particles; public class ParticleType<T extends ParticleOptions> {}",
            "net/minecraft/core/particles/SimpleParticleType.java" to "package net.minecraft.core.particles; public class SimpleParticleType extends ParticleType<SimpleParticleType> implements ParticleOptions {}",
            "net/minecraft/client/particle/SpriteSet.java" to "package net.minecraft.client.particle; public interface SpriteSet { net.minecraft.client.renderer.texture.TextureAtlasSprite get(net.minecraft.util.RandomSource random); }",
            "net/minecraft/client/particle/ParticleRenderType.java" to "package net.minecraft.client.particle; public interface ParticleRenderType { ParticleRenderType PARTICLE_SHEET_OPAQUE = null; ParticleRenderType PARTICLE_SHEET_TRANSLUCENT = null; ParticleRenderType TERRAIN_SHEET = null; ParticleRenderType PARTICLE_SHEET_LIT = null; ParticleRenderType NO_RENDER = null; }",
            "net/minecraft/client/particle/Particle.java" to particleBase.replace("PARTICLE_METHOD", "public abstract ParticleRenderType getRenderType();"),
            "net/minecraft/client/particle/TextureSheetParticle.java" to """
                package net.minecraft.client.particle;
                public abstract class TextureSheetParticle extends Particle {
                    protected float quadSize;
                    protected TextureSheetParticle(net.minecraft.client.multiplayer.ClientLevel l,double x,double y,double z,double xs,double ys,double zs) { super(l,x,y,z,xs,ys,zs); }
                    public void pickSprite(SpriteSet sprites) {}
                }
            """,
            "net/minecraft/client/particle/ParticleProvider.java" to """
                package net.minecraft.client.particle;
                public interface ParticleProvider<T extends net.minecraft.core.particles.ParticleOptions> {
                    Particle createParticle(T type,net.minecraft.client.multiplayer.ClientLevel level,double x,double y,double z,double xs,double ys,double zs);
                }
            """,
            "net/neoforged/neoforge/client/event/RegisterParticleProvidersEvent.java" to """
                package net.neoforged.neoforge.client.event;
                import net.minecraft.client.particle.*;
                import net.minecraft.core.particles.*;
                public class RegisterParticleProvidersEvent {
                    public <T extends ParticleOptions> void registerSpriteSet(ParticleType<T> type, SpriteRegistration<T> registration) {}
                    public <T extends ParticleOptions> void registerSpecial(ParticleType<T> type, ParticleProvider<T> provider) {}
                    public interface SpriteRegistration<T extends ParticleOptions> { ParticleProvider<T> create(SpriteSet sprites); }
                }
            """
        ).forEach { (path, code) -> put(api, path, code) }
        return root to api
    }
    private fun run(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText() } }

    @Test fun `emitted sprite bridge preserves source tick constructor arguments motion draws and broad SDK quad types`() {
        val (root, api) = fixture("accepted")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Leaf.java").readText()
        val sourceType = StaticJavaParser.parse(leaf).getClassByName("Leaf").orElseThrow()
        val targetType = StaticJavaParser.parse(output).getClassByName("Leaf").orElseThrow()
        assertEquals(sourceType.getMethodsByName("tick").single().body, targetType.getMethodsByName("tick").single().body)
        assertEquals(sourceType.constructors.single().body, targetType.constructors.single().body)
        assertTrue(output.contains("extends com.modporter.generated.example.v2612.client.particle.LegacyTextureSheetParticle"), output)
        assertTrue(output.contains("LegacyParticleProvider<SimpleParticleType>"), output)
        assertTrue(output.contains("SingleQuadParticle particle;"), output)
        assertTrue(output.contains("instanceof SingleQuadParticle"), output)
        put(api, "net/minecraft/client/particle/Particle.java", particleBase.replace("PARTICLE_METHOD", "public abstract ParticleRenderType getGroup();"))
        put(api, "net/minecraft/client/particle/ParticleRenderType.java", "package net.minecraft.client.particle; public enum ParticleRenderType { SINGLE_QUADS }")
        put(api, "net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public class Level {
                protected final net.minecraft.util.RandomSource random = new net.minecraft.util.RandomSource();
                public int accessorReads;
                public net.minecraft.util.RandomSource getRandom() { accessorReads++; return random; }
            }
        """)
        put(api, "net/minecraft/client/particle/SingleQuadParticle.java", """
            package net.minecraft.client.particle;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            public abstract class SingleQuadParticle extends Particle {
                protected float quadSize; protected TextureAtlasSprite sprite;
                protected SingleQuadParticle(ClientLevel l,double x,double y,double z,TextureAtlasSprite sprite) { super(l,x,y,z); this.sprite=sprite;this.quadSize=random.nextFloat(); }
                public ParticleRenderType getGroup() { return ParticleRenderType.SINGLE_QUADS; }
                protected void setSprite(TextureAtlasSprite sprite) { this.sprite=sprite; }
                protected abstract Layer getLayer();
                public static class Layer { public static final Layer OPAQUE=new Layer(); public static final Layer TRANSLUCENT=new Layer(); }
            }
        """)
        put(api, "net/minecraft/client/particle/ParticleProvider.java", """
            package net.minecraft.client.particle;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.core.particles.ParticleOptions;
            import net.minecraft.util.RandomSource;
            public interface ParticleProvider<T extends ParticleOptions> {
                Particle createParticle(T type,ClientLevel level,double x,double y,double z,double xs,double ys,double zs,RandomSource random);
                interface Sprite<T extends ParticleOptions> {
                    SingleQuadParticle createParticle(T type,ClientLevel level,double x,double y,double z,double xs,double ys,double zs,RandomSource random);
                }
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/RegisterParticleProvidersEvent.java", """
            package net.neoforged.neoforge.client.event;
            import net.minecraft.client.particle.*; import net.minecraft.core.particles.*;
            public class RegisterParticleProvidersEvent {
                public <T extends ParticleOptions> void registerSpriteSet(ParticleType<T> type, SpriteRegistration<T> registration) {}
                public interface SpriteRegistration<T extends ParticleOptions> { ParticleProvider<T> create(SpriteSet sprites); }
            }
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            import net.minecraft.client.particle.*;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.core.particles.SimpleParticleType;
            import net.minecraft.util.RandomSource;
            public class Probe {
                static int arguments;
                static double arg() { return ++arguments; }
                static class Seeded extends com.modporter.generated.example.v2612.client.particle.LegacyTextureSheetParticle {
                    Seeded(double x,double y,double z,java.util.function.DoubleSupplier source) { super(new ClientLevel(),1,2,3,x,y,z,source); }
                    protected Layer getLayer() { return Layer.OPAQUE; }
                    double[] velocity() { return new double[]{xd,yd,zd}; }
                    int floats() { return random.floatReads; }
                    int sprite() { return sprite.id; }
                }
                static void exact(double a,double b) { if (Double.doubleToLongBits(a)!=Double.doubleToLongBits(b)) throw new AssertionError("legacy motion differs: "+a+" / "+b); }
                public static void verify() {
                    double[] draws={0.1,0.2,0.3,0.4,0.5}; int[] reads={0};
                    Seeded seeded=new Seeded(0.4,0.5,0.6,()->draws[reads[0]++]);
                    double x=0.4+(0.1*2.0-1.0)*0.4F, y=0.5+(0.2*2.0-1.0)*0.4F, z=0.6+(0.3*2.0-1.0)*0.4F;
                    double speed=(0.4+0.5+1.0)*0.15F, length=Math.sqrt(x*x+y*y+z*z);
                    double[] actual=seeded.velocity(); exact(actual[0],x/length*speed*0.4F);exact(actual[1],y/length*speed*0.4F+0.1F);exact(actual[2],z/length*speed*0.4F);
                    if(reads[0]!=5 || seeded.floats()!=2) throw new AssertionError("motion or per-particle RNG draw count changed");
                    SpriteSet sprites=random->new TextureAtlasSprite(random.nextInt(16)); seeded.pickSprite(sprites);
                    if(seeded.sprite()!=1 || seeded.floats()!=2) throw new AssertionError("sprite RNG source changed");
                    Seeded zero=new Seeded(0,0,0,()->0.5);
                    for(double value:zero.velocity()) if(!Double.isNaN(value)) throw new AssertionError("legacy zero-length motion was clamped");
                    Leaf.Factory factory=new Leaf.Factory(sprites); ParticleProvider<SimpleParticleType> sdk=factory;
                    RandomSource callerRandom=new RandomSource();
                    Particle particle=sdk.createParticle(new SimpleParticleType(),new ClientLevel(),arg(),arg(),arg(),arg(),arg(),arg(),callerRandom);
                    if(!(particle instanceof Leaf p) || p.getLayer()!=SingleQuadParticle.Layer.OPAQUE || Leaf.creations!=1 || arguments!=6) throw new AssertionError("source factory dispatch or argument evaluation changed");
                    if(callerRandom.floatReads!=0 || callerRandom.intReads!=0) throw new AssertionError("new provider RNG replaced source RNG");
                    if(sdk.createParticle(new SimpleParticleType(),new ClientLevel(),-1,0,0,0,0,0,callerRandom)!=null || factory.createParticle(new SimpleParticleType(),new ClientLevel(),-1,0,0,0,0,0)!=null) throw new AssertionError("null source particle or legacy call changed");
                    SingleQuadParticle vanilla=new SingleQuadParticle(new ClientLevel(),0,0,0,null) { protected Layer getLayer() { return Layer.TRANSLUCENT; } };
                    if(!new Holder().accepts(vanilla)) throw new AssertionError("SDK type alias excluded native quad subclasses");
                    if(new Holder().sample()!=1 || Holder.receiverReads!=1 || Holder.WORLD.accessorReads!=1) throw new AssertionError("level RNG receiver evaluation changed");
                }
            }
        """)
        val classes = temp.resolve("classes").createDirectories()
        val files = listOf(root.resolve("src/main/java"), api).flatMap { dir -> Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics, *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { it.loadClass("example.Probe").getMethod("verify").invoke(null) }
    }

    @Test fun `the source lit particle atlas follows the vanilla opaque sheet migration`() {
        val (root, api) = fixture("lit-sheet", leaf.replace("PARTICLE_SHEET_OPAQUE;", "PARTICLE_SHEET_LIT;"))
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val source = root.resolve("src/main/java/example/Leaf.java").readText()
        assertTrue("SingleQuadParticle.Layer.OPAQUE" in source, source)
        assertTrue("PARTICLE_SHEET_LIT" !in source, source)
    }

    @Test fun `dynamic rendering target entry collisions escaped render states and namespace collisions refuse atomically`() {
        val variants = listOf(
            leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "if (creations > 0) return ParticleRenderType.PARTICLE_SHEET_OPAQUE; return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;"),
            leaf.replace("PARTICLE_SHEET_OPAQUE;", "NO_RENDER;"),
            leaf.replace("final SpriteSet sprites;", "public Particle createParticle(SimpleParticleType t, ClientLevel l, double x,double y,double z,double xs,double ys,double zs,net.minecraft.util.RandomSource random) { return null; } final SpriteSet sprites;"),
            leaf.replace("public static int creations;", "public static int creations; int net;"),
            leaf.replace("public static int creations;", "public static int creations; ParticleRenderType escaped;"))
        for ((index, text) in variants.withIndex()) {
            val (root, api) = fixture("refused-$index", text)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unsupported particle transport accepted")
            assertEquals(before, snapshot(root))
        }
    }

    private val noDepth = """
        package example;
        import com.mojang.blaze3d.systems.RenderSystem;
        import com.mojang.blaze3d.vertex.BufferBuilder;
        import com.mojang.blaze3d.vertex.DefaultVertexFormat;
        import com.mojang.blaze3d.vertex.Tesselator;
        import com.mojang.blaze3d.vertex.VertexFormat;
        import net.minecraft.client.particle.ParticleRenderType;
        import net.minecraft.client.renderer.texture.TextureAtlas;
        import net.minecraft.client.renderer.texture.TextureManager;
        public class ModTypes {
            public static final ParticleRenderType NO_DEPTH = new ParticleRenderType() {
                public BufferBuilder begin(Tesselator tesselator, TextureManager textures) {
                    RenderSystem.depthMask(false);
                    RenderSystem.disableDepthTest();
                    RenderSystem.enableBlend();
                    RenderSystem.defaultBlendFunc();
                    RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_PARTICLES);
                    return tesselator.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                }
                @Override public String toString() { return "example:no_depth"; }
            };
        }
    """.trimIndent()

    private fun renderStateApi(api: Path) = mapOf(
        "com/mojang/blaze3d/systems/RenderSystem.java" to """
            package com.mojang.blaze3d.systems;
            public class RenderSystem {
                public static void depthMask(boolean mask) {} public static void enableDepthTest() {} public static void disableDepthTest() {}
                public static void enableBlend() {} public static void disableBlend() {} public static void defaultBlendFunc() {}
                public static void setShaderTexture(int unit, net.minecraft.resources.ResourceLocation texture) {}
            }
        """,
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
        "com/mojang/blaze3d/vertex/BufferBuilder.java" to "package com.mojang.blaze3d.vertex; public class BufferBuilder {}",
        "com/mojang/blaze3d/vertex/VertexFormat.java" to "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS, LINES } }",
        "com/mojang/blaze3d/vertex/DefaultVertexFormat.java" to "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final VertexFormat PARTICLE = new VertexFormat(); public static final VertexFormat BLOCK = new VertexFormat(); }",
        "com/mojang/blaze3d/vertex/Tesselator.java" to "package com.mojang.blaze3d.vertex; public class Tesselator { public BufferBuilder begin(VertexFormat.Mode mode, VertexFormat format) { return new BufferBuilder(); } }",
        "net/minecraft/client/renderer/texture/TextureManager.java" to "package net.minecraft.client.renderer.texture; public class TextureManager {}",
        "net/minecraft/client/renderer/texture/TextureAtlas.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlas { public static final net.minecraft.resources.ResourceLocation LOCATION_PARTICLES = null, LOCATION_BLOCKS = null; }",
        "net/minecraft/client/particle/ParticleRenderType.java" to """
            package net.minecraft.client.particle;
            public interface ParticleRenderType {
                ParticleRenderType PARTICLE_SHEET_OPAQUE = null; ParticleRenderType PARTICLE_SHEET_TRANSLUCENT = null; ParticleRenderType TERRAIN_SHEET = null;
                com.mojang.blaze3d.vertex.BufferBuilder begin(com.mojang.blaze3d.vertex.Tesselator tesselator, net.minecraft.client.renderer.texture.TextureManager textures);
                default boolean isTranslucent() { return true; }
            }
        """
    ).forEach { (path, code) -> put(api, path, code) }

    @Test fun `project render type constants bind their complete legacy state to one target layer`() {
        val (root, api) = fixture("custom-layer", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.NO_DEPTH;"))
        renderStateApi(api)
        put(root, "src/main/java/example/ModTypes.java", noDepth)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val types = root.resolve("src/main/java/example/ModTypes.java").readText()
        assertTrue(types.contains("public static final net.minecraft.client.particle.SingleQuadParticle.Layer NO_DEPTH = new net.minecraft.client.particle.SingleQuadParticle.Layer(true, net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_PARTICLES"), types)
        assertTrue(types.contains("CompareOp.ALWAYS_PASS, false)"), types)
        assertTrue(types.contains("BlendFunction.TRANSLUCENT"), types)
        assertTrue(types.contains("fromNamespaceAndPath(\"example\", \"pipeline/particle/mod_types/no_depth\")"), types)
        assertFalse(types.contains("import com.mojang.blaze3d.systems.RenderSystem;"), types)
        assertFalse(types.contains("ParticleRenderType"), types)
        val particle = root.resolve("src/main/java/example/Leaf.java").readText()
        assertTrue(particle.contains("public net.minecraft.client.particle.SingleQuadParticle.Layer getLayer() {\n        return ModTypes.NO_DEPTH;") ||
            particle.contains("getLayer() { return ModTypes.NO_DEPTH; }"), particle)
    }

    @Test fun `project render types with inherited state effects or escaped values refuse atomically`() {
        val variants = listOf(
            noDepth.replace("RenderSystem.enableBlend();\n", ""),
            noDepth.replace("RenderSystem.disableDepthTest();", "RenderSystem.disableDepthTest(); System.out.println();"),
            noDepth.replace("RenderSystem.depthMask(false);", "RenderSystem.depthMask(Boolean.FALSE);"),
            noDepth.replace("DefaultVertexFormat.PARTICLE", "DefaultVertexFormat.BLOCK"),
            noDepth.replace("public class ModTypes {", "public class ModTypes { static Object escaped() { return NO_DEPTH; }"))
        for ((index, text) in variants.withIndex()) {
            val (root, api) = fixture("custom-refused-$index", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.NO_DEPTH;"))
            renderStateApi(api)
            put(root, "src/main/java/example/ModTypes.java", text)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unsupported custom particle state accepted: $index")
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun `terrain sheet particles follow their sprite atlas on the translucent particle pipeline`() {
        val (root, api) = fixture("terrain", leaf.replace("PARTICLE_SHEET_OPAQUE;", "TERRAIN_SHEET;")
            .replace("@Override public void tick()", "public int getLightColor(float partial) { return 240; }\n    @Override public void tick()"))
        put(api, "net/minecraft/client/particle/ParticleRenderType.java", "package net.minecraft.client.particle; public interface ParticleRenderType { ParticleRenderType PARTICLE_SHEET_OPAQUE = null; ParticleRenderType PARTICLE_SHEET_TRANSLUCENT = null; ParticleRenderType TERRAIN_SHEET = null; ParticleRenderType PARTICLE_SHEET_LIT = null; }")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Leaf.java").readText()
        assertTrue(output.contains("getLayer() { return legacyTranslucentSpriteLayer(); }"), output)
        // 1.21.1 getLightColor(float) is 26.1.2 getLightCoords(float); an un-annotated override keeps overriding.
        assertTrue(output.contains("public int getLightCoords(float partial) { return 240; }"), output)
        val base = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/particle/LegacyTextureSheetParticle.java").readText()
        assertTrue(base.contains("new SingleQuadParticle.Layer(true, this.sprite.atlasLocation(), net.minecraft.client.renderer.RenderPipelines.TRANSLUCENT_PARTICLE)"), base)
        assertFalse(base.contains("@SPRITE_ATLAS_LAYER@"), base)
    }

    @Test fun `a render override that prepares state before the inherited quad becomes the same extraction`() {
        val prelude = "public void render(com.mojang.blaze3d.vertex.VertexConsumer buffer, net.minecraft.client.Camera camera, float partial) { this.quadSize = partial; super.render(buffer, camera, partial); }"
        fun leafWith(method: String) = leaf.replace("@Override public void tick()", "$method\n    @Override public void tick()")
        fun stubs(api: Path) {
            put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}")
            put(api, "net/minecraft/client/Camera.java", "package net.minecraft.client; public class Camera {}")
            put(api, "net/minecraft/client/particle/TextureSheetParticle.java", """
                package net.minecraft.client.particle;
                public abstract class TextureSheetParticle extends Particle {
                    protected float quadSize;
                    protected TextureSheetParticle(net.minecraft.client.multiplayer.ClientLevel l,double x,double y,double z,double xs,double ys,double zs) { super(l,x,y,z,xs,ys,zs); }
                    public void pickSprite(SpriteSet sprites) {}
                    public void render(com.mojang.blaze3d.vertex.VertexConsumer buffer, net.minecraft.client.Camera camera, float partial) {}
                }
            """)
        }
        val (root, api) = fixture("render-prelude", leafWith(prelude))
        stubs(api)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Leaf.java").readText()
        assertTrue(output.contains("public void extract(net.minecraft.client.renderer.state.level.QuadParticleRenderState buffer, net.minecraft.client.Camera camera, float partial)"), output)
        assertTrue(output.contains("this.quadSize = partial;"), output)
        assertTrue(output.contains("super.extract(buffer, camera, partial);"), output)
        val variants = listOf(
            prelude.replace("this.quadSize = partial; super.render(buffer, camera, partial);", "super.render(buffer, camera, partial); this.quadSize = partial;"),
            prelude.replace("this.quadSize = partial;", "this.quadSize = partial; buffer.hashCode();"),
            prelude.replace("super.render(buffer, camera, partial);", "super.render(buffer, camera, 0.5F);"))
        for ((index, method) in variants.withIndex()) {
            val (refusedRoot, refusedApi) = fixture("render-refused-$index", leafWith(method))
            stubs(refusedApi)
            val before = snapshot(refusedRoot)
            assertTrue(run(refusedRoot, refusedApi).errors.isNotEmpty(), "unsupported particle render override accepted: $index")
            assertEquals(before, snapshot(refusedRoot))
        }
    }

    @Test fun `a render override that substitutes the camera rotation around the inherited quad becomes the facing mode`() {
        val rotated = "public void render(com.mojang.blaze3d.vertex.VertexConsumer vb, net.minecraft.client.Camera info, float pt) { " +
            "org.joml.Quaternionf rotation = info.rotation(); org.joml.Quaternionf prevRotation = new org.joml.Quaternionf(rotation); " +
            "rotation.set(1, 0, 0, 1); rotation.normalize(); super.render(vb, info, pt); rotation.set(0, 0, 0, 1); rotation.mul(prevRotation); }"
        fun leafWith(method: String) = leaf.replace("@Override public void tick()", "$method\n    @Override public void tick()")
        fun stubs(api: Path) {
            put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}")
            put(api, "org/joml/Quaternionf.java", """
                package org.joml;
                public class Quaternionf {
                    public Quaternionf() {} public Quaternionf(Quaternionf source) {}
                    public Quaternionf set(float x, float y, float z, float w) { return this; } public Quaternionf normalize() { return this; }
                    public Quaternionf mul(Quaternionf q) { return this; }
                }
            """)
            put(api, "net/minecraft/client/Camera.java", "package net.minecraft.client; public class Camera { public org.joml.Quaternionf rotation() { return null; } }")
            put(api, "net/minecraft/client/particle/TextureSheetParticle.java", """
                package net.minecraft.client.particle;
                public abstract class TextureSheetParticle extends Particle {
                    protected float quadSize;
                    protected TextureSheetParticle(net.minecraft.client.multiplayer.ClientLevel l,double x,double y,double z,double xs,double ys,double zs) { super(l,x,y,z,xs,ys,zs); }
                    public void pickSprite(SpriteSet sprites) {}
                    public void render(com.mojang.blaze3d.vertex.VertexConsumer buffer, net.minecraft.client.Camera camera, float partial) {}
                }
            """)
        }
        val (root, api) = fixture("render-rotation", leafWith(rotated))
        stubs(api)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Leaf.java").readText()
        assertFalse(output.contains("public void render(") || output.contains("public void extract("), output)
        assertTrue(output.contains("public net.minecraft.client.particle.SingleQuadParticle.FacingCameraMode getFacingCameraMode()"), output)
        assertTrue(Regex("""target\.set\(1, 0, 0, 1\);\s*target\.normalize\(\);""").containsMatchIn(output), output)
        // A camera rotation not restored after the quad, a non-constant rotation, or another facing mode has no extraction contract.
        val variants = listOf(
            rotated.replace(" rotation.mul(prevRotation);", ""),
            rotated.replace("rotation.set(1, 0, 0, 1);", "rotation.set(pt, 0, 0, 1);"),
            rotated + " public net.minecraft.client.particle.SingleQuadParticle.FacingCameraMode getFacingCameraMode() { return null; }")
        for ((index, method) in variants.withIndex()) {
            val (refusedRoot, refusedApi) = fixture("render-rotation-refused-$index", leafWith(method))
            stubs(refusedApi)
            val before = snapshot(refusedRoot)
            assertTrue(run(refusedRoot, refusedApi).errors.isNotEmpty(), "unsupported camera rotation override accepted: $index")
            assertEquals(before, snapshot(refusedRoot))
        }
    }

    @Test fun `a render override that emits its own camera quad becomes the template quad under an exact symmetry`() {
        val emission = """
            public void render(com.mojang.blaze3d.vertex.VertexConsumer buffer, net.minecraft.client.Camera camera, float partial) {
                this.alpha = partial;
                float lx = (float) this.x; float ly = (float) this.y; float lz = (float) this.z;
                org.joml.Quaternionf q = new org.joml.Quaternionf();
                org.joml.Vector3f[] corners = new org.joml.Vector3f[]{CORNERS};
                float size = this.getQuadSize(partial);
                for (int i = 0; i < 4; i++) { org.joml.Vector3f c = corners[i]; c.rotate(q); c.mul(size); c.add(lx, ly, lz); }
                float u = this.getU0(); float u1 = this.getU1(); float v = this.getV0(); float v1 = this.getV1();
                int light = this.getLightColor(partial);
                buffer.addVertex(corners[0].x(), corners[0].y(), corners[0].z()).setUv(u1, v1).setColor(this.rCol, this.gCol, this.bCol, this.alpha).setLight(light);
                buffer.addVertex(corners[1].x(), corners[1].y(), corners[1].z()).setUv(u1, v).setColor(this.rCol, this.gCol, this.bCol, this.alpha).setLight(light);
                buffer.addVertex(corners[2].x(), corners[2].y(), corners[2].z()).setUv(u, v).setColor(this.rCol, this.gCol, this.bCol, this.alpha).setLight(light);
                buffer.addVertex(corners[3].x(), corners[3].y(), corners[3].z()).setUv(u, v1).setColor(this.rCol, this.gCol, this.bCol, this.alpha).setLight(light);
            }
        """.trimIndent()
        fun corners(vararg points: Pair<Int, Int>) = points.joinToString(", ") { (x, y) -> "new org.joml.Vector3f(${x}.0F, ${y}.0F, 0.0F)" }
        fun leafWith(method: String) = leaf.replace("@Override public void tick()", "$method\n    @Override public void tick()")
        fun stubs(api: Path) {
            put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", """
                package com.mojang.blaze3d.vertex;
                public interface VertexConsumer {
                    VertexConsumer addVertex(float x, float y, float z);
                    VertexConsumer setUv(float u, float v);
                    VertexConsumer setColor(float r, float g, float b, float a);
                    VertexConsumer setLight(int light);
                }
            """)
            put(api, "net/minecraft/client/Camera.java", "package net.minecraft.client; public class Camera {}")
            put(api, "org/joml/Quaternionf.java", "package org.joml; public class Quaternionf { public Quaternionf() {} public Quaternionf(Quaternionf q) {} public Quaternionf(float x, float y, float z, float w) {} public Quaternionf mul(Quaternionf q) { return this; } }")
            put(api, "org/joml/Vector3f.java", """
                package org.joml;
                public class Vector3f {
                    public Vector3f(float x, float y, float z) {}
                    public float x() { return 0; } public float y() { return 0; } public float z() { return 0; }
                    public Vector3f rotate(Quaternionf q) { return this; } public Vector3f mul(float s) { return this; } public Vector3f add(float x, float y, float z) { return this; }
                }
            """)
            put(api, "net/minecraft/client/particle/TextureSheetParticle.java", """
                package net.minecraft.client.particle;
                public abstract class TextureSheetParticle extends Particle {
                    protected float quadSize, rCol, gCol, bCol, alpha;
                    protected TextureSheetParticle(net.minecraft.client.multiplayer.ClientLevel l,double x,double y,double z,double xs,double ys,double zs) { super(l,x,y,z,xs,ys,zs); }
                    public void pickSprite(SpriteSet sprites) {}
                    public float getQuadSize(float partial) { return quadSize; }
                    protected float getU0() { return 0; } protected float getU1() { return 1; } protected float getV0() { return 0; } protected float getV1() { return 1; }
                    public int getLightColor(float partial) { return 0; }
                    public void render(com.mojang.blaze3d.vertex.VertexConsumer buffer, net.minecraft.client.Camera camera, float partial) {}
                }
            """)
        }
        val mirrored = emission.replace("CORNERS", corners(-1 to -1, -1 to 1, 1 to 1, 1 to -1))
        val vanilla = emission.replace("CORNERS", corners(1 to -1, 1 to 1, -1 to 1, -1 to -1))
        for ((name, method, expected) in listOf(
            Triple("mirrored", mirrored, "this.extractRotatedQuad(buffer, new org.joml.Quaternionf(q).mul(new org.joml.Quaternionf(0.0F, 1.0F, 0.0F, 0.0F)), lx, ly, lz, partial);"),
            Triple("vanilla", vanilla, "this.extractRotatedQuad(buffer, q, lx, ly, lz, partial);"))) {
            val (root, api) = fixture("custom-quad-$name", leafWith(method))
            stubs(api)
            val result = run(root, api)
            assertTrue(result.errors.isEmpty(), "$name: " + result.errors.joinToString())
            val output = root.resolve("src/main/java/example/Leaf.java").readText()
            assertTrue(output.contains("public void extract(net.minecraft.client.renderer.state.level.QuadParticleRenderState buffer, net.minecraft.client.Camera camera, float partial)"), output)
            assertTrue(output.contains("this.alpha = partial;"), output)
            assertTrue(output.contains(expected), output)
            assertFalse(output.contains("addVertex"), output)
            assertFalse(output.contains("getQuadSize"), output)
        }
        val cornerLine = mirrored.lineSequence().single { "Vector3f[] corners" in it }.trim()
        val sizeLine = "float size = this.getQuadSize(partial);"
        val uvLine = "float u = this.getU0(); float u1 = this.getU1(); float v = this.getV0(); float v1 = this.getV1();"
        val shifted = mirrored.replace(cornerLine, "")
            .replace(uvLine, "")
            .replace(sizeLine, "$sizeLine $uvLine for (int plane = 0; plane < 4; plane++) { $cornerLine")
            .replace("c.rotate(q);", "c.add(0, 1, 0); c.rotate(q);")
            .replace("corners[0].x()", "(float) ((double) corners[0].x())")
            .replace(".setLight(light);\n}", ".setLight(light);\n}}")
        val (shiftedRoot, shiftedApi) = fixture("shifted-planes", leafWith(shifted))
        stubs(shiftedApi)
        val shiftedResult = run(shiftedRoot, shiftedApi)
        assertTrue(shiftedResult.errors.isEmpty(), shiftedResult.errors.joinToString())
        val shiftedOutput = shiftedRoot.resolve("src/main/java/example/Leaf.java").readText()
        assertContains(shiftedOutput, "for (int plane = 0; plane < 4; plane++)")
        assertContains(shiftedOutput, "new org.joml.Vector3f(0.0F, 1.0F, 0.0F).rotate(q).mul(size).add(lx, ly, lz)")
        assertContains(shiftedOutput, "size, u, u1, v, v1,")
        assertFalse(shiftedOutput.contains("addVertex"), shiftedOutput)
        val shaded = mirrored.replace("float u = this.getU0(); float u1 = this.getU1();",
            "float u = partial > 0.5F ? this.getU1() : this.getU0(); float u1 = partial > 0.5F ? this.getU0() : this.getU1();")
            .replace("int light = this.getLightColor(partial);", "int light = partial > 0.5F ? 15728880 : this.getLightColor(partial);")
        val (shadedRoot, shadedApi) = fixture("shaded-quad", leafWith(shaded))
        stubs(shadedApi)
        val shadedResult = run(shadedRoot, shadedApi)
        assertTrue(shadedResult.errors.isEmpty(), shadedResult.errors.joinToString())
        val shadedOutput = shadedRoot.resolve("src/main/java/example/Leaf.java").readText()
        assertContains(shadedOutput, "partial > 0.5F ? this.getU1() : this.getU0()")
        assertContains(shadedOutput, "partial > 0.5F ? 15728880 : this.getLightCoords(partial)")
        assertContains(shadedOutput, "buffer.add(this.getLayer(), lx, ly, lz,")
        assertFalse(shadedOutput.contains("addVertex"), shadedOutput)
        val refused = listOf(
            // A quarter turn has no exact float quaternion.
            emission.replace("CORNERS", corners(1 to 1, -1 to 1, -1 to -1, 1 to -1)),
            // UVs that are not the template's in vertex order.
            mirrored.replace(".setUv(u1, v1)", ".setUv(v1, u1)"),
            mirrored.replace(".setUv(u, v1)", ".setUv(u1, v1)"),
            // State written between the reads and the emission would change the extracted quad.
            mirrored.replace("int light = this.getLightColor(partial);", "int light = this.getLightColor(partial); this.alpha = 0.5F;"),
            // The prelude may not touch the legacy buffer.
            mirrored.replace("this.alpha = partial;", "this.alpha = partial; buffer.hashCode();"),
            // A colour that is not the particle's own.
            mirrored.replace("setColor(this.rCol, this.gCol, this.bCol, this.alpha).setLight(light);\n    buffer.addVertex(corners[1]", "setColor(1.0F, this.gCol, this.bCol, this.alpha).setLight(light);\n    buffer.addVertex(corners[1]"))
        for ((index, method) in refused.withIndex()) {
            val (root, api) = fixture("custom-quad-refused-$index", leafWith(method))
            stubs(api)
            val before = snapshot(root)
            assertTrue(run(root, api).errors.isNotEmpty(), "unsupported custom particle quad accepted: $index")
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun `project drip particles pass a null sprite to the 26_1_2 constructor and pick it where 1_21_1 did`() {
        val (root, api) = fixture("drip", """
            package example;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.particle.DripParticle;
            import net.minecraft.world.level.material.Fluid;
            public abstract class Leaf extends DripParticle {
                public Leaf(ClientLevel level, double x, double y, double z, Fluid fluid) { super(level, x, y, z, fluid); }
            }
        """)
        val dropSource = """
            package example;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.particle.*;
            import net.minecraft.core.particles.SimpleParticleType;
            import net.minecraft.world.level.material.Fluid;
            public class Drop extends Leaf {
                protected Drop(ClientLevel level, double x, double y, double z, Fluid fluid) { super(level, x, y, z, fluid); this.gravity = 0.0F; }
                public static class Factory implements ParticleProvider<SimpleParticleType> {
                    private final SpriteSet sprite;
                    public Factory(SpriteSet sprite) { this.sprite = sprite; }
                    public Particle createParticle(SimpleParticleType type, ClientLevel level, double x, double y, double z, double xs, double ys, double zs) {
                        Drop drop = new Drop(level, x, y, z, null);
                        drop.pickSprite(this.sprite);
                        return drop;
                    }
                }
            }
        """
        put(root, "src/main/java/example/Drop.java", dropSource)
        put(api, "net/minecraft/world/level/material/Fluid.java", "package net.minecraft.world.level.material; public abstract class Fluid {}")
        put(api, "net/minecraft/client/particle/DripParticle.java", """
            package net.minecraft.client.particle;
            public class DripParticle extends TextureSheetParticle {
                protected float gravity;
                protected DripParticle(net.minecraft.client.multiplayer.ClientLevel l, double x, double y, double z, net.minecraft.world.level.material.Fluid f) { super(l,x,y,z,0,0,0); }
                public ParticleRenderType getRenderType() { return ParticleRenderType.PARTICLE_SHEET_OPAQUE; }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val leaf = root.resolve("src/main/java/example/Leaf.java").readText()
        assertTrue(leaf.contains("extends DripParticle") && leaf.contains("super(level, x, y, z, fluid, null);"), leaf)
        assertTrue(leaf.contains("public void pickSprite(net.minecraft.client.particle.SpriteSet sprites) {") &&
            leaf.contains("this.setSprite(sprites.get(this.random));"), leaf)
        val drop = root.resolve("src/main/java/example/Drop.java").readText()
        assertTrue(drop.contains("super(level, x, y, z, fluid);") && drop.contains("drop.pickSprite(this.sprite);") && !drop.contains("void pickSprite"), drop)
        // The 1.21.1 constructor widening has nothing left to widen: the 26.1.2 constructor is public.
        val at = com.modporter.rules.neoforge1211to2612.Neo2612AccessTransformers.migrate(
            "public net.minecraft.client.particle.DripParticle <init>(Lnet/minecraft/client/multiplayer/ClientLevel;DDDLnet/minecraft/world/level/material/Fluid;)V\n")
        assertTrue(at.errors.isEmpty(), at.errors.joinToString())
        assertTrue(at.text.startsWith("# ModPorter 26.1.2: ") && at.text.contains("every <init> of net.minecraft.client.particle.DripParticle is already public"), at.text)
        // A project subclass choosing its own sprite needs its own contract.
        val (own, ownApi) = fixture("drip-own")
        put(own, "src/main/java/example/Drop.java", dropSource)
        put(own, "src/main/java/example/Leaf.java", """
            package example;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.particle.DripParticle;
            import net.minecraft.world.level.material.Fluid;
            public abstract class Leaf extends DripParticle {
                public Leaf(ClientLevel level, double x, double y, double z, Fluid fluid) { super(level, x, y, z, fluid); }
                public void pickSprite(net.minecraft.client.particle.SpriteSet sprites) {}
            }
        """)
        val refused = run(own, ownApi)
        assertTrue(refused.errors.joinToString().contains("declares its own sprite selection"), refused.errors.joinToString())
    }

    @Test fun `legacy SDK provider without a texture subclass retains its unrestricted Particle result`() {
        val text = """
            package example;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.particle.ParticleProvider;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.core.particles.SimpleParticleType;
            class GenericProvider implements ParticleProvider<SimpleParticleType> {
                public Particle createParticle(SimpleParticleType type,ClientLevel level,double x,double y,double z,double xs,double ys,double zs) { return opaque(); }
                static Particle opaque() { return null; }
            }
        """.trimIndent()
        val (root, api) = fixture("generic-provider", text)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Leaf.java").readText()
        assertTrue(output.contains("LegacyParticleProvider<SimpleParticleType>"), output)
        assertTrue(output.contains("return opaque();"), output)
        assertFalse(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/particle/LegacyTextureSheetParticle.java").exists())
        val bridge = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/particle/LegacyParticleProvider.java").readText()
        assertFalse(bridge.contains("SingleQuadParticle"), bridge)
    }

    private val cube = """
        package example;
        import com.mojang.blaze3d.platform.GlStateManager;
        import com.mojang.blaze3d.systems.RenderSystem;
        import com.mojang.blaze3d.vertex.BufferBuilder;
        import com.mojang.blaze3d.vertex.DefaultVertexFormat;
        import com.mojang.blaze3d.vertex.Tesselator;
        import com.mojang.blaze3d.vertex.VertexConsumer;
        import com.mojang.blaze3d.vertex.VertexFormat;
        import net.minecraft.client.Camera;
        import net.minecraft.client.multiplayer.ClientLevel;
        import net.minecraft.client.particle.Particle;
        import net.minecraft.client.particle.ParticleRenderType;
        import net.minecraft.client.renderer.texture.TextureAtlas;
        import net.minecraft.client.renderer.texture.TextureManager;
        public class Cube extends Particle {
            private static final ParticleRenderType RENDER_TYPE = new ParticleRenderType() {
                public BufferBuilder begin(Tesselator tesselator, TextureManager textures) {
                    RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_PARTICLES);
                    RenderSystem.depthMask(false);
                    RenderSystem.enableBlend();
                    RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
                    return tesselator.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                }
            };
            public Cube(ClientLevel level, double x, double y, double z) { super(level, x, y, z); }
            @Override public void render(VertexConsumer buffer, Camera camera, float partial) { buffer.addVertex((float) this.x, (float) this.y, (float) this.z); }
            @Override public ParticleRenderType getRenderType() { return RENDER_TYPE; }
        }
    """.trimIndent()

    private fun geometryApi(api: Path) {
        renderStateApi(api)
        put(api, "com/mojang/blaze3d/platform/GlStateManager.java", """
            package com.mojang.blaze3d.platform;
            public class GlStateManager {
                public enum SourceFactor { ONE, ZERO, SRC_ALPHA, ONE_MINUS_SRC_ALPHA }
                public enum DestFactor { ONE, ZERO, SRC_ALPHA, ONE_MINUS_SRC_ALPHA }
            }
        """)
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.blaze3d.platform.GlStateManager;
            public class RenderSystem {
                public static void depthMask(boolean mask) {} public static void enableDepthTest() {} public static void disableDepthTest() {}
                public static void enableBlend() {} public static void disableBlend() {} public static void defaultBlendFunc() {}
                public static void blendFunc(GlStateManager.SourceFactor source, GlStateManager.DestFactor dest) {}
                public static void setShaderTexture(int unit, net.minecraft.resources.ResourceLocation texture) {}
            }
        """)
        put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", "package com.mojang.blaze3d.vertex; public interface VertexConsumer { VertexConsumer addVertex(float x, float y, float z); }")
        put(api, "net/minecraft/client/Camera.java", "package net.minecraft.client; public class Camera {}")
        put(api, "net/minecraft/client/particle/Particle.java", particleBase.replace("PARTICLE_METHOD",
            "public abstract ParticleRenderType getRenderType(); public abstract void render(com.mojang.blaze3d.vertex.VertexConsumer buffer, net.minecraft.client.Camera camera, float partial);"))
    }

    @Test fun `a particle with its own geometry draws through a generated group with its proven begin state`() {
        val (root, api) = fixture("geometry")
        geometryApi(api)
        put(root, "src/main/java/example/Cube.java", cube)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Cube.java").readText()
        assertTrue(output.contains("public class Cube extends com.modporter.generated.example.v2612.client.particle.LegacyParticle"), output)
        assertTrue(output.contains("private static final net.minecraft.client.particle.ParticleRenderType RENDER_TYPE = com.modporter.generated.example.v2612.client.particle.LegacyParticleGroups.CUBE__RENDER_TYPE;"), output)
        assertTrue(output.contains("public net.minecraft.client.particle.ParticleRenderType getGroup()"), output)
        assertTrue(output.contains("public void render(VertexConsumer buffer, Camera camera, float partial)"), output)
        assertFalse(output.contains("RenderSystem"), output)
        assertFalse(output.contains("import com.mojang.blaze3d.platform.GlStateManager;"), output)
        val groups = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/particle/LegacyParticleGroups.java").readText()
        assertTrue(groups.contains("public static final ParticleRenderType CUBE__RENDER_TYPE = new ParticleRenderType(\"example:cube/render_type\");"), groups)
        assertTrue(groups.contains("new com.mojang.blaze3d.pipeline.ColorTargetState(com.mojang.blaze3d.pipeline.BlendFunction.ADDITIVE)"), groups)
        assertTrue(groups.contains("new com.mojang.blaze3d.pipeline.DepthStencilState(com.mojang.blaze3d.platform.CompareOp.LESS_THAN_OR_EQUAL, false)"), groups)
        assertTrue(groups.contains("true, resource(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_PARTICLES));"), groups)
        assertTrue(groups.contains("event.register(CUBE__RENDER_TYPE, engine -> new Group(engine, CUBE__RENDER_TYPE, CUBE__RENDER_TYPE_SPEC));"), groups)
        assertFalse(groups.contains("@GROUPS@") || groups.contains("@REGISTRATIONS@") || groups.contains("@MODID@"), groups)
        val base = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/particle/LegacyParticle.java").readText()
        assertTrue(base.contains("public abstract void render(VertexConsumer buffer, Camera camera, float partialTick);"), base)
        assertTrue(result.notes.any { it.text.contains("depth test LESS_THAN_OR_EQUAL (inherited in 1.21.1") }, result.notes.joinToString { it.text })
    }

    @Test fun `a direct Particle subclass using ParticleRenderType CUSTOM routes through LegacyParticleGroups CUSTOM`() {
        val (root, api) = fixture("custom-group")
        geometryApi(api)
        put(api, "net/minecraft/client/particle/ParticleRenderType.java", """
            package net.minecraft.client.particle;
            public interface ParticleRenderType {
                ParticleRenderType CUSTOM = new ParticleRenderType() {};
                ParticleRenderType PARTICLE_SHEET_OPAQUE = new ParticleRenderType() {};
                ParticleRenderType PARTICLE_SHEET_TRANSLUCENT = new ParticleRenderType() {};
                ParticleRenderType PARTICLE_SHEET_LIT = new ParticleRenderType() {};
                ParticleRenderType TERRAIN_SHEET = new ParticleRenderType() {};
                ParticleRenderType NO_RENDER = new ParticleRenderType() {};
            }
        """)
        put(root, "src/main/java/example/CustomGeo.java", """
            package example;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.Camera;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.particle.ParticleRenderType;
            public class CustomGeo extends Particle {
                public CustomGeo(ClientLevel level, double x, double y, double z) { super(level, x, y, z); }
                @Override public ParticleRenderType getRenderType() { return ParticleRenderType.CUSTOM; }
                @Override public void render(VertexConsumer buffer, Camera camera, float partial) {}
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/CustomGeo.java").readText()
        assertTrue(output.contains("extends com.modporter.generated.example.v2612.client.particle.LegacyParticle"), output)
        assertTrue(output.contains("public net.minecraft.client.particle.ParticleRenderType getGroup()"), output)
        assertTrue(output.contains("return com.modporter.generated.example.v2612.client.particle.LegacyParticleGroups.CUSTOM;"), output)
        val groups = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/particle/LegacyParticleGroups.java").readText()
        assertTrue(groups.contains("public static final ParticleRenderType CUSTOM = new ParticleRenderType(\"example:custom\");"), groups)
        assertTrue(groups.contains("event.register(CUSTOM, engine -> new CustomGroup(engine, CUSTOM));"), groups)
    }

    @Test fun `particle geometry groups refuse unproven inherited state and mixed constants atomically`() {
        val modTypes = """
            package example;
            import com.mojang.blaze3d.platform.GlStateManager;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.BufferBuilder;
            import com.mojang.blaze3d.vertex.DefaultVertexFormat;
            import com.mojang.blaze3d.vertex.Tesselator;
            import com.mojang.blaze3d.vertex.VertexFormat;
            import net.minecraft.client.particle.ParticleRenderType;
            import net.minecraft.client.renderer.texture.TextureAtlas;
            import net.minecraft.client.renderer.texture.TextureManager;
            public class ModTypes {
                public static final ParticleRenderType ADD = new ParticleRenderType() {
                    public BufferBuilder begin(Tesselator tesselator, TextureManager textures) {
                        RenderSystem.depthMask(false);
                        RenderSystem.enableBlend();
                        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
                        RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_PARTICLES);
                        return tesselator.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                    }
                };
            }
        """.trimIndent()
        val variants = listOf(
            // Another project type disables the depth test in a batch that may precede the inheriting one.
            Triple(leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.NO_DEPTH;"), cube, noDepth),
            // A solid particle pass type has no proven depth state.
            Triple(leaf, cube.replace("    };\n", "        @Override public boolean isTranslucent() { return false; }\n    };\n"), null),
            // glBlendFunc(SRC_ALPHA, ONE_MINUS_SRC_ALPHA) is skipped by the 1.21.1 state cache and keeps the previous alpha factors.
            Triple(leaf, cube.replace("SourceFactor.ONE, GlStateManager.DestFactor.ONE", "SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA"), null),
            // One constant for sprite quads and for geometry.
            Triple(leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.ADD;"), cube.replace("return RENDER_TYPE;", "return ModTypes.ADD;"), modTypes),
            // The 26.1.2 group key collides with a source member.
            Triple(leaf, cube.replace("public Cube(", "public net.minecraft.client.particle.ParticleRenderType getGroup() { return RENDER_TYPE; }\n    public Cube("), null),
            // A geometry particle returning an SDK render type has no group contract.
            Triple(leaf, cube.replace("return RENDER_TYPE;", "return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;"), null))
        for ((index, variant) in variants.withIndex()) {
            val (leafText, cubeText, types) = variant
            val (root, api) = fixture("geometry-refused-$index", leafText)
            geometryApi(api)
            put(root, "src/main/java/example/Cube.java", cubeText)
            if (types != null) put(root, "src/main/java/example/ModTypes.java", types)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unproven particle geometry state accepted: $index")
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun `a hash bound library texture binding becomes a uniform texture of the same texels`() {
        val (root, api) = fixture("library-texture")
        geometryApi(api)
        put(api, "lib/Textures.java", "package lib; public enum Textures { BLANK; public void bind() {} }")
        put(root, "src/main/java/example/Cube.java", cube.replace("RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_PARTICLES);", "Textures.BLANK.bind();")
            .replace("package example;\n", "package example;\nimport lib.Textures;\n"))
        // The library jar: the compiled owner class and the texture resource whose hashes the contract binds.
        val classes = temp.resolve("library-classes").createDirectories()
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), api.resolve("lib/Textures.java").toString()))
        val classBytes = classes.resolve("lib/Textures.class").readBytes()
        val image = byteArrayOf(1, 2, 3, 4)
        val jar = temp.resolve("library.jar")
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("lib/Textures.class")); zip.write(classBytes); zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("assets/lib/textures/blank.png")); zip.write(image); zip.closeEntry()
        }
        fun sha(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val bundled = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/particle-contracts.json")).bufferedReader().use { it.readText() }
        val document = kotlinx.serialization.json.Json.parseToJsonElement(bundled).let { it as kotlinx.serialization.json.JsonObject }
        val entry = """{"module": "lib.group:lib", "sourceVersion": "1.0", "owner": "lib.Textures", "classSha256": "${sha(classBytes)}", "constant": "BLANK",
            "method": "bind", "resource": "assets/lib/textures/blank.png", "resourceSha256": "${sha(image)}", "width": 16, "height": 16, "argb": "FFFFFFFF",
            "license": "test", "evidence": "test"}"""
        val contract = kotlinx.serialization.json.JsonObject(document + ("libraryTextures" to kotlinx.serialization.json.Json.parseToJsonElement("[$entry]"))).toString()
        fun contracts(version: String): Neo2612ParticleContracts {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val parser = com.github.javaparser.JavaParser(config)
            val units = listOf("Cube", "Leaf").map { parser.parse(root.resolve("src/main/java/example/$it.java")).result.get() }
            val modules = listOf(com.modporter.platforms.neoforge.ResolvedSourceModule("lib.group", "lib", version, jar, "compileClasspath"))
            return Neo2612ParticleContracts(root, units, solver, { modules }, contract)
        }
        val groups = contracts("1.0").generated().entries.single { it.key.fileName.toString() == "LegacyParticleGroups.java" }.value
        assertTrue(groups.contains("true, uniform(\"example:blank\", 16, 16, 0xFFFFFFFF));"), groups)
        assertTrue(groups.contains("Textures.BLANK (lib.group:lib:1.0): every texel 0xFFFFFFFF"), groups)
        val refused = assertFailsWith<IllegalArgumentException> { contracts("1.1") }
        assertTrue(refused.message!!.contains("was derived from lib.group:lib:1.0; the project resolves 1.1"), refused.message)
    }

    @Test fun `a library scene renderer that drew every particle render type gets a mixin adding the generated groups`() {
        val (root, api) = fixture("scene-renderer")
        geometryApi(api)
        put(root, "src/main/java/example/Cube.java", cube)
        put(api, "lib/Scene.java", "package lib; public class Scene { public void renderParticles() {} }")
        val classes = temp.resolve("scene-classes").createDirectories()
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), api.resolve("lib/Scene.java").toString()))
        val classBytes = classes.resolve("lib/Scene.class").readBytes()
        val jar = temp.resolve("scene.jar")
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("lib/Scene.class")); zip.write(classBytes); zip.closeEntry()
        }
        fun sha(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val bundled = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/particle-contracts.json")).bufferedReader().use { it.readText() }
        val document = kotlinx.serialization.json.Json.parseToJsonElement(bundled).let { it as kotlinx.serialization.json.JsonObject }
        // The bundled Ponder contract names its pinned 26.1.2 coordinate, which dependencies.json pins.
        val ponder = document.getValue("sceneRenderers").let { it as kotlinx.serialization.json.JsonArray }.single().let { it as kotlinx.serialization.json.JsonObject }
        assertEquals("net.createmod.ponder:ponder-neoforge:1.0.52+mc26.1.2", (ponder.getValue("targetCoordinate") as kotlinx.serialization.json.JsonPrimitive).content)
        fun contract(target: String) = kotlinx.serialization.json.JsonObject(document + ("sceneRenderers" to kotlinx.serialization.json.Json.parseToJsonElement(
            """[{"module": "net.createmod.ponder:ponder-neoforge", "sourceVersion": "1.0", "sourceClass": "lib.Scene", "sourceClassSha256": "${sha(classBytes)}",
            "targetCoordinate": "$target", "targetClass": "lib.TargetScene", "targetClassSha256": "${"0".repeat(64)}", "mixin": "LegacyPonderParticlesMixin",
            "license": "test", "evidence": "test"}]"""))).toString()
        fun contracts(version: String?, target: String = "net.createmod.ponder:ponder-neoforge:1.0.52+mc26.1.2"): Neo2612ParticleContracts {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val parser = com.github.javaparser.JavaParser(config)
            val units = listOf("Cube", "Leaf").map { parser.parse(root.resolve("src/main/java/example/$it.java")).result.get() }
            val modules = if (version == null) emptyList() else
                listOf(com.modporter.platforms.neoforge.ResolvedSourceModule("net.createmod.ponder", "ponder-neoforge", version, jar, "compileClasspath"))
            return Neo2612ParticleContracts(root, units, solver, { modules }, contract(target))
        }
        val accepted = contracts("1.0")
        val mixin = accepted.sceneMixins.single()
        assertEquals("LegacyPonderParticlesMixin", mixin.name)
        assertEquals("lib.TargetScene", mixin.target)
        assertEquals(com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins.Side.CLIENT, mixin.side)
        assertTrue(mixin.source.contains("@Pseudo\n@Mixin(targets = \"lib.TargetScene\")"), mixin.source)
        assertTrue(mixin.source.contains("import com.modporter.generated.example.v2612.client.particle.LegacyParticleGroups;"), mixin.source)
        assertTrue(mixin.source.contains("group.extractRenderState(LegacyParticleGroups.UNCULLED, camera, partialTicks)"), mixin.source)
        assertTrue(mixin.source.contains("1.21.1 net.createmod.ponder:ponder-neoforge:1.0 PonderWorldParticles"), mixin.source)
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(mixin.source.replace("@PACKAGE@", "")), mixin.source)
        val groups = accepted.generated().entries.single { it.key.fileName.toString() == "LegacyParticleGroups.java" }.value
        assertTrue(groups.contains("public static final List<ParticleRenderType> TYPES = List.of(CUBE__RENDER_TYPE);"), groups)
        assertTrue(groups.contains("public static final Frustum UNCULLED"), groups)
        assertTrue(accepted.notes().any { it.text.contains("`LegacyPonderParticlesMixin` adds this mod's particle groups (CUBE__RENDER_TYPE)") },
            accepted.notes().joinToString { it.text })
        // Without the library no scene drew the groups; another version or another pinned coordinate has no contract.
        assertTrue(contracts(null).sceneMixins.isEmpty())
        val version = assertFailsWith<IllegalArgumentException> { contracts("1.1") }
        assertTrue(version.message!!.contains("the project resolves 1.1, which has no scene renderer contract"), version.message)
        val pinned = assertFailsWith<IllegalArgumentException> { contracts("1.0", "net.createmod.ponder:ponder-neoforge:9.9") }
        assertTrue(pinned.message!!.contains("dependencies.json pins net.createmod.ponder:ponder-neoforge:1.0.52+mc26.1.2"), pinned.message)
    }

    @Test fun `WaterDropParticle subclass, conditional render type, and ParticleEngine register migrate cleanly`() {
        val code = """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.particle.*;
            import net.minecraft.core.particles.SimpleParticleType;
            import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
            public class Leaf extends WaterDropParticle {
                boolean translucent;
                public Leaf(ClientLevel level, double x, double y, double z) { super(level, x, y, z); }
                @Override public ParticleRenderType getRenderType() {
                    return translucent ? ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT : ParticleRenderType.PARTICLE_SHEET_OPAQUE;
                }
                public static class SpriteFactory implements ParticleProvider<SimpleParticleType> {
                    public SpriteFactory(SpriteSet sprites) {}
                    @Override public Particle createParticle(SimpleParticleType t, ClientLevel l, double x, double y, double z, double xs, double ys, double zs) { return null; }
                }
                public static void register(RegisterParticleProvidersEvent event, SimpleParticleType a, SimpleParticleType b) {
                    Minecraft.getInstance().particleEngine.register(a, sprites -> null);
                    Minecraft.getInstance().particleEngine.register(a, SpriteFactory::new);
                    Minecraft.getInstance().particleEngine.register(b, (type, lvl, x, y, z, xs, ys, zs) -> null);
                }
            }
        """
        val (root, api) = fixture("water-drop-and-engine", code)
        put(api, "net/minecraft/client/particle/WaterDropParticle.java", """
            package net.minecraft.client.particle;
            public class WaterDropParticle extends TextureSheetParticle {
                protected WaterDropParticle(net.minecraft.client.multiplayer.ClientLevel l,double x,double y,double z) { super(l,x,y,z,0,0,0); }
            }
        """)
        put(api, "net/minecraft/client/particle/ParticleEngine.java", """
            package net.minecraft.client.particle;
            public class ParticleEngine {
                public <T extends net.minecraft.core.particles.ParticleOptions> void register(net.minecraft.core.particles.ParticleType<T> type, SpriteParticleRegistration<T> factory) {}
                public <T extends net.minecraft.core.particles.ParticleOptions> void register(net.minecraft.core.particles.ParticleType<T> type, ParticleProvider<T> provider) {}
                public interface SpriteParticleRegistration<T extends net.minecraft.core.particles.ParticleOptions> { ParticleProvider<T> create(SpriteSet sprites); }
            }
        """)
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft {
                public net.minecraft.client.particle.ParticleEngine particleEngine;
                public static Minecraft getInstance() { return null; }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Leaf.java").readText()
        assertTrue(output.contains("super(level, x, y, z, null);"), output)
        assertTrue(output.contains("public void pickSprite(net.minecraft.client.particle.SpriteSet sprites)"), output)
        assertTrue(output.contains("getLayer()"), output)
        assertTrue(output.contains("event.registerSpriteSet(a, sprites -> null);"), output)
        assertTrue(output.contains("event.registerSpriteSet(a, SpriteFactory::new);"), output)
        assertTrue(output.contains("event.registerSpecial(b, (type, lvl, x, y, z, xs, ys, zs) -> null);"), output)
    }

    @Test fun `effectively final translucent sprite render type with default src-alpha pair maps to Layer TRANSLUCENT and rejects reassignment or conflicting blend`() {
        val transparentType = """
            package example;
            import com.mojang.blaze3d.platform.GlStateManager;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.BufferBuilder;
            import com.mojang.blaze3d.vertex.DefaultVertexFormat;
            import com.mojang.blaze3d.vertex.Tesselator;
            import com.mojang.blaze3d.vertex.VertexFormat;
            import net.minecraft.client.particle.ParticleRenderType;
            import net.minecraft.client.renderer.texture.TextureAtlas;
            import net.minecraft.client.renderer.texture.TextureManager;
            public class ModTypes {
                public static ParticleRenderType SHEET_TRANSPARENT = new ParticleRenderType() {
                    public BufferBuilder begin(Tesselator tesselator, TextureManager textures) {
                        RenderSystem.depthMask(true);
                        RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_PARTICLES);
                        RenderSystem.enableBlend();
                        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
                        return tesselator.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                    }
                    public String toString() { return "SHEET_TRANSPARENT"; }
                };
            }
        """.trimIndent()
        val (root, api) = fixture("effectively-final-transparent", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.SHEET_TRANSPARENT;"))
        geometryApi(api)
        put(root, "src/main/java/example/ModTypes.java", transparentType)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val types = root.resolve("src/main/java/example/ModTypes.java").readText()
        assertTrue(types.contains("public static net.minecraft.client.particle.SingleQuadParticle.Layer SHEET_TRANSPARENT = net.minecraft.client.particle.SingleQuadParticle.Layer.TRANSLUCENT;"), types)
        assertFalse(types.contains("java.lang.reflect"), types)

        // Negative 1: reassigned non-final static field refuses atomically.
        val (r1, a1) = fixture("reassigned-static-type", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.SHEET_TRANSPARENT;"))
        geometryApi(a1)
        put(r1, "src/main/java/example/ModTypes.java", transparentType.replace("public class ModTypes {", "public class ModTypes {\n    static void mutate() { SHEET_TRANSPARENT = null; }"))
        val before1 = snapshot(r1)
        assertTrue(run(r1, a1).errors.isNotEmpty())
        assertEquals(before1, snapshot(r1))

        // Negative 2: conflicting custom blendFunc(ONE, ONE) prevents default-blend cache proof and refuses atomically.
        val (r2, a2) = fixture("conflicting-blend-type", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.SHEET_TRANSPARENT;"))
        geometryApi(a2)
        put(r2, "src/main/java/example/ModTypes.java", transparentType)
        put(r2, "src/main/java/example/Cube.java", cube)
        val before2 = snapshot(r2)
        assertTrue(run(r2, a2).errors.isNotEmpty())
        assertEquals(before2, snapshot(r2))

        // Negative 3: non-translucent (solid pass) with blendFunc(SRC_ALPHA, ONE_MINUS_SRC_ALPHA) refuses atomically.
        val (r3, a3) = fixture("solid-pass-default-blend", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.SHEET_TRANSPARENT;"))
        geometryApi(a3)
        put(r3, "src/main/java/example/ModTypes.java", transparentType.replace("public String toString() { return \"SHEET_TRANSPARENT\"; }", "public boolean isTranslucent() { return false; }\n        public String toString() { return \"SHEET_TRANSPARENT\"; }"))
        val before3 = snapshot(r3)
        assertTrue(run(r3, a3).errors.isNotEmpty())
        assertEquals(before3, snapshot(r3))

        // Optional mod JAR on compile classpath implementing ParticleRenderType is skipped when not required in neoforge.mods.toml,
        // while a required mod JAR or non-mod library JAR implementing ParticleRenderType still fails closed.
        val (r4, a4) = fixture("optional-vs-required-jar", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.SHEET_TRANSPARENT;"))
        geometryApi(a4)
        put(r4, "src/main/java/example/ModTypes.java", transparentType)
        val extraSrc = temp.resolve("extra-prt-src").createDirectories()
        val extraOut = temp.resolve("extra-prt-cls").createDirectories()
        val implFile = put(extraSrc, "other/OtherType.java", "package other; public class OtherType implements net.minecraft.client.particle.ParticleRenderType { public com.mojang.blaze3d.vertex.BufferBuilder begin(com.mojang.blaze3d.vertex.Tesselator t, net.minecraft.client.renderer.texture.TextureManager m) { return null; } }")
        val apiPrt = a4.resolve("net/minecraft/client/particle/ParticleRenderType.java")
        val apiBuf = a4.resolve("com/mojang/blaze3d/vertex/BufferBuilder.java")
        val apiTes = a4.resolve("com/mojang/blaze3d/vertex/Tesselator.java")
        val apiTex = a4.resolve("net/minecraft/client/renderer/texture/TextureManager.java")
        val apiFmt = a4.resolve("com/mojang/blaze3d/vertex/VertexFormat.java")
        assertEquals(0, requireNotNull(ToolProvider.getSystemJavaCompiler()).run(null, null, null,
            "-proc:none", "-d", extraOut.toString(), implFile.toString(), apiPrt.toString(), apiBuf.toString(), apiTes.toString(), apiTex.toString(), apiFmt.toString()))
        val implBytes = extraOut.resolve("other/OtherType.class").readBytes()
        fun makeJar(name: String, modsToml: String?): Path {
            val jar = temp.resolve(name)
            java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("other/OtherType.class")); zip.write(implBytes); zip.closeEntry()
                if (modsToml != null) {
                    zip.putNextEntry(java.util.zip.ZipEntry("META-INF/neoforge.mods.toml")); zip.write(modsToml.toByteArray()); zip.closeEntry()
                }
            }
            return jar
        }
        val optJar = makeJar("opt-mod.jar", "[[mods]]\nmodId=\"optmod\"\n")
        val libJar = makeJar("bare-lib.jar", null)
        put(r4, "src/main/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"example\"\n[[dependencies.example]]\nmodId=\"neoforge\"\nmandatory=true\n")
        fun runWithJar(jar: Path): Neo2612ParticleContracts {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(a4, config)); solver.add(JavaParserTypeSolver(r4.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val parser = com.github.javaparser.JavaParser(config)
            val units = listOf("Leaf", "ModTypes").map { parser.parse(r4.resolve("src/main/java/example/$it.java")).result.get() }
            val mod = listOf(com.modporter.platforms.neoforge.ResolvedSourceModule("other", "other", "1.0", jar, "compileClasspath"))
            return Neo2612ParticleContracts(r4, units, solver, { mod })
        }
        runWithJar(optJar) // Optional mod JAR ignored -> succeeds.
        assertFailsWith<IllegalArgumentException> { runWithJar(libJar) } // Non-mod JAR still fails closed.
        put(r4, "src/main/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"example\"\n[[dependencies.example]]\nmodId=\"optmod\"\ntype=\"required\"\n")
        assertFailsWith<IllegalArgumentException> { runWithJar(optJar) } // Required mod JAR fails closed.
    }

    @Test fun `redundant light layer, balanced activeTexture toggle, and verified no-alpha-cutoff particle shader emit GLSL 330 pipeline`() {
        val (root, api) = fixture("no-alpha-cutoff-shader", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.ADDITIVE;"))
        geometryApi(api)
        put(api, "net/minecraft/client/renderer/LightTexture.java", "package net.minecraft.client.renderer; public class LightTexture { public void turnOnLightLayer() {} }")
        put(api, "net/minecraft/client/renderer/ShaderInstance.java", """
            package net.minecraft.client.renderer;
            public class ShaderInstance {
                public ShaderInstance(Object prov, net.minecraft.resources.ResourceLocation id, com.mojang.blaze3d.vertex.VertexFormat fmt) {}
            }
        """)
        put(api, "net/minecraft/client/renderer/GameRenderer.java", """
            package net.minecraft.client.renderer;
            public class GameRenderer {
                public LightTexture lightTexture() { return new LightTexture(); }
                public static ShaderInstance getParticleShader() { return null; }
            }
        """)
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft {
                public final net.minecraft.client.renderer.GameRenderer gameRenderer = new net.minecraft.client.renderer.GameRenderer();
                public static Minecraft getInstance() { return new Minecraft(); }
            }
        """)
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation {
                public static ResourceLocation fromNamespaceAndPath(String ns, String path) { return null; }
            }
        """)
        put(api, "org/lwjgl/opengl/GL13.java", "package org.lwjgl.opengl; public class GL13 { public static final int GL_TEXTURE0 = 33984; public static final int GL_TEXTURE2 = 33986; }")
        put(api, "net/neoforged/neoforge/client/event/RegisterShadersEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RegisterShadersEvent {
                public Object getResourceProvider() { return null; }
                public void registerShader(net.minecraft.client.renderer.ShaderInstance s, java.util.function.Consumer<net.minecraft.client.renderer.ShaderInstance> cb) {}
            }
        """)
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.blaze3d.platform.GlStateManager;
            import java.util.function.Supplier;
            import net.minecraft.client.renderer.ShaderInstance;
            import net.minecraft.resources.ResourceLocation;
            public class RenderSystem {
                public static void activeTexture(int unit) {}
                public static void depthMask(boolean v) {}
                public static void enableDepthTest() {}
                public static void disableDepthTest() {}
                public static void enableBlend() {}
                public static void disableBlend() {}
                public static void defaultBlendFunc() {}
                public static void blendFunc(GlStateManager.SourceFactor s, GlStateManager.DestFactor d) {}
                public static void setShader(Supplier<ShaderInstance> s) {}
                public static void setShaderTexture(int unit, ResourceLocation loc) {}
            }
        """)
        put(root, "src/main/resources/assets/example/shaders/core/no_cutoff.json", """
            {"vertex":"particle","fragment":"example:no_cutoff"}
        """)
        put(root, "src/main/resources/assets/example/shaders/core/no_cutoff.fsh", """
            #version 150
            #moj_import <fog.glsl>
            uniform sampler2D Sampler0;
            uniform vec4 ColorModulator;
            uniform float FogStart;
            uniform float FogEnd;
            uniform vec4 FogColor;
            in float vertexDistance;
            in vec2 texCoord0;
            in vec4 vertexColor;
            out vec4 fragColor;
            void main() {
                vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
                fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
            }
        """)
        val modTypesSrc = """
            package example;
            import com.mojang.blaze3d.platform.GlStateManager;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.*;
            import java.util.function.Supplier;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.particle.ParticleRenderType;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.client.renderer.ShaderInstance;
            import net.minecraft.client.renderer.texture.TextureAtlas;
            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.RegisterShadersEvent;
            import org.lwjgl.opengl.GL13;
            public class ModTypes {
                private static Supplier<ShaderInstance> SHADER = GameRenderer::getParticleShader;
                public static final ParticleRenderType ADDITIVE = new ParticleRenderType() {
                    @Override public BufferBuilder begin(Tesselator tesselator, TextureManager manager) {
                        Minecraft.getInstance().gameRenderer.lightTexture().turnOnLightLayer();
                        RenderSystem.activeTexture(GL13.GL_TEXTURE2);
                        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
                        RenderSystem.depthMask(false);
                        RenderSystem.setShader(SHADER);
                        RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_PARTICLES);
                        RenderSystem.enableBlend();
                        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                        return tesselator.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                    }
                };
                public static void onRegisterShaders(RegisterShadersEvent event) {
                    ShaderInstance s = new ShaderInstance(event.getResourceProvider(), ResourceLocation.fromNamespaceAndPath("example", "no_cutoff"), DefaultVertexFormat.PARTICLE);
                    event.registerShader(s, loaded -> SHADER = () -> loaded);
                }
            }
        """.trimIndent()
        put(root, "src/main/java/example/ModTypes.java", modTypesSrc)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val updated = root.resolve("src/main/java/example/ModTypes.java").readText()
        assertTrue(updated.contains("core/modporter_particle_no_alpha_cutoff"), updated)
        assertTrue(updated.contains("SourceFactor.SRC_ALPHA"), updated)
        val generatedFsh = root.resolve("src/main/resources/assets/example/shaders/core/modporter_particle_no_alpha_cutoff.fsh")
        assertTrue(Files.isRegularFile(generatedFsh))
        assertTrue(generatedFsh.readText().contains("#version 330") && !generatedFsh.readText().contains("discard"))

        // Negative 1: unbalanced activeTexture left on GL_TEXTURE2 fails closed
        val (rBadUnit, aBadUnit) = fixture("bad-active-unit", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.ADDITIVE;"))
        put(rBadUnit, "src/main/resources/assets/example/shaders/core/no_cutoff.json", """{"vertex":"particle","fragment":"example:no_cutoff"}""")
        put(rBadUnit, "src/main/resources/assets/example/shaders/core/no_cutoff.fsh", root.resolve("src/main/resources/assets/example/shaders/core/no_cutoff.fsh").readText())
        put(rBadUnit, "src/main/java/example/ModTypes.java", modTypesSrc.replace("RenderSystem.activeTexture(GL13.GL_TEXTURE0);", ""))
        assertTrue(run(rBadUnit, aBadUnit).errors.isNotEmpty())

        // Negative 2: custom shader with extra uniform / custom math fails closed
        val (rBadShader, aBadShader) = fixture("bad-custom-shader", leaf.replace("return ParticleRenderType.PARTICLE_SHEET_OPAQUE;", "return ModTypes.ADDITIVE;"))
        put(rBadShader, "src/main/resources/assets/example/shaders/core/no_cutoff.json", """{"vertex":"particle","fragment":"example:no_cutoff"}""")
        put(rBadShader, "src/main/resources/assets/example/shaders/core/no_cutoff.fsh", """
            #version 150
            #moj_import <fog.glsl>
            uniform sampler2D Sampler0;
            uniform float CustomFactor;
            void main() { vec4 color = texture(Sampler0, texCoord0) * CustomFactor; fragColor = color; }
        """)
        put(rBadShader, "src/main/java/example/ModTypes.java", modTypesSrc)
        assertTrue(run(rBadShader, aBadShader).errors.isNotEmpty())
    }
}

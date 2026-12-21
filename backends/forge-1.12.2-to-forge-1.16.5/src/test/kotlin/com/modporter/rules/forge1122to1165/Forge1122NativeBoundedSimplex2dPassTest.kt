package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeBoundedSimplex2dPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeBoundedSimplex2dPass.TARGET_ENV)
    private val runtime=System.getenv(Forge1122NativeBoundedSimplex2dPass.RUNTIME_ENV)
    private val base="""
        import java.util.Random;
        import net.minecraft.world.gen.NoiseGeneratorSimplex;
        class Carrier {
            private static final NoiseGeneratorSimplex GEN = new NoiseGeneratorSimplex(new Random(17L));
            double area(int x,int y){return GEN.getValue(x,y);}
            double time(long tick){return GEN.getValue((tick % 24000L) / 100.0D,1);}
        }
    """.trimIndent()
    private fun ready()=assumeTrue(source!=null&&target!=null&&runtime!=null)
    private fun write(raw:String,withIntent:Boolean=true):Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent);Files.writeString(f,raw)
        if(withIntent){
            val manifest=root.resolve("src/main/resources/META-INF/mods.toml")
            Files.createDirectories(manifest.parent)
            Files.writeString(manifest,"""
                modLoader="javafml"
                loaderVersion="[36,37)"
                license="MIT"
                [[mods]]
                modId="simplex_fixture"
                version="1.0.0"
                [[dependencies.simplex_fixture]]
                modId="modporter_legacy1122_simplex2d"
                mandatory=true
                versionRange="[1.0.0]"
                ordering="AFTER"
                side="BOTH"
            """.trimIndent())
            Files.writeString(root.resolve("build.gradle"),"""
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft {version = "1.12.2-14.23.5.2859"}
                dependencies {compileOnly files(System.getenv("MODPORTER_FORGE1122_BOUNDED_SIMPLEX2D_RUNTIME_ABI"))}
            """.trimIndent())
        }
        return f
    }
    private fun pass()=Forge1122NativeBoundedSimplex2dPass(source,target,null,runtime)
    @Test fun boundedIntegerAndRemainderScopesKeepArgumentOrderAndExistingRandom() {
        ready()
        val file=write(base)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(base,Files.readString(file))
        assertEquals(1,pass().apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("LegacySimplex2D(new Random(17L))"))
        assertTrue(after.contains("GEN.getValue((tick % 24000L) / 100.0D,1)"))
    }
    @Test fun heldNonfiniteOpenNominalAndReflectivePathsDoNotWrite() {
        ready()
        for(raw in listOf(
            base.replace("GEN.getValue(x,y)","GEN.getValue(Double.NaN,y)"),
            base.replace("int x,int y","double x,int y"),
            base.replace("private static final","public static final"),
            base.replace("GEN.getValue(x,y)","GEN.getValue(x+1.0D,y)"),
            base.replace("return GEN.getValue(x,y);","GEN.xo=1; return GEN.getValue(x,y);"),
            base.replace("class Carrier {","class Carrier {Object exposes(){return GEN;}")
        )){
            val f=write(raw);assertTrue(pass().apply(root).changes.isEmpty());assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongRuntimeAndAbsentDeploymentOrProfileKeepBytes() {
        val f=write(base,false)
        assertTrue(Forge1122NativeBoundedSimplex2dPass(source,null,null,runtime).apply(root).changes.isEmpty())
        if(source!=null&&target!=null&&runtime!=null){
            assertTrue(pass().apply(root).changes.isEmpty())
            write(base)
            assertTrue(Forge1122NativeBoundedSimplex2dPass(source,target,null,source).apply(root).changes.isEmpty())
        }
        assertEquals(base,Files.readString(f))
    }
}

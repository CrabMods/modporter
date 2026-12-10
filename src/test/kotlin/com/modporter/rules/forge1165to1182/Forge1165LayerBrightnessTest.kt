package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1165LayerBrightnessTest {
    @TempDir lateinit var temp: Path
    private val project get() = temp.resolve("project")
    private val inputs get() = temp.resolve("inputs")

    private fun source(root: Path, fqcn: String, code: String): Path {
        val p = root.resolve(fqcn.replace('.', '/') + ".java")
        Files.createDirectories(p.parent)
        return Files.writeString(p, code.trimIndent())
    }

    private fun compile(files: List<Path>, output: Path, api: Path? = null) {
        Files.createDirectories(output)
        val args = listOf("--release", "17", "-d", output.toString()) +
            (if (api == null) emptyList() else listOf("-cp", api.toString())) + files.map(Path::toString)
        val err = ByteArrayOutputStream()
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, err, *args.toTypedArray()), err.toString())
    }

    private fun api(target: Boolean, bad: Boolean = false, root: Path = inputs): Path {
        val role = if (target) "target" else "source"
        val local = if (bad) "bad-" + role else role
        val ep = if (target) "net.minecraft.world.entity" else "net.minecraft.entity"
        val wp = if (target) "net.minecraft.world.level" else "net.minecraft.world"
        val world = if (target) "Level" else "World"
        val field = if (target) "level" else "world"
        val getter = if (target) "getBrightness" else "getLightFor"
        val member = if (bad) "different" else getter
        val light = if (target) "LightLayer" else "LightType"
        val port = if (target) "BlockAndTintGetter" else "IBlockDisplayReader"
        val pp = if (target) "net.minecraft.core" else "net.minecraft.util.math"
        val src = temp.resolve(local+"-src")
        val files = listOf(
            source(src,pp+".BlockPos","package $pp; public class BlockPos { public int x; public BlockPos(int x){this.x=x;} }"),
            source(src,wp+"."+light,"package $wp; public enum $light { SKY, BLOCK }"),
            source(src,wp+"."+port,"""
                package $wp;
                import $pp.BlockPos;
                public interface $port {
                    default int $member($light layer, BlockPos p){return layer==$light.SKY ? p.x+10 : p.x+2;}
                }
            """),
            source(src,wp+"."+world,"""
                package $wp;
                public class $world implements $port {
                    public $world(boolean side){}
                }
            """),
            source(src,ep+".Entity","""
                package $ep;
                import $wp.$world;
                public class Entity {
                    public final $world $field;
                    public Entity(boolean sky){$field=new $world(sky);}
                }
            """),
            source(src,ep+".LivingEntity","package $ep; public class LivingEntity extends Entity { public LivingEntity(boolean s){super(s);} }"),
            source(src,"api.Caller","""
                package api;
                import $ep.LivingEntity;
                import $pp.BlockPos;
                public class Caller {
                    public static int reads;
                    public static LivingEntity entity(boolean s){reads++; return new LivingEntity(s);}
                    public static BlockPos pos(int x){reads++; return new BlockPos(x);}
                }
            """)
        )
        val classes = temp.resolve(local+"-classes")
        compile(files,classes)
        val receipts=Files.createDirectories(root.resolve("forge1165to1182"))
        val jar=receipts.resolve(role+"-named.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { z ->
            Files.walk(classes).use { entries ->
                entries.filter { Files.isRegularFile(it) }.sorted().forEach { p ->
                    z.putNextEntry(JarEntry(classes.relativize(p).toString()))
                    Files.copy(p,z)
                    z.closeEntry()
                }
            }
        }
        Files.writeString(jar.resolveSibling(jar.fileName.toString()+".sha256"),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar))))
        return jar
    }

    @Test fun retainsNativeLayerAndPositionEvaluationOrder() {
        val old=api(false); val next=api(true)
        val s=source(project.resolve("src/main/java"),"fixture.Probe","""
            package fixture;
            import api.Caller;
            import net.minecraft.world.LightType;
            public class Probe {
                public static String value(boolean sky) {
                    Caller.reads=0;
                    int block = Caller.entity(sky).world.getLightFor(LightType.BLOCK, Caller.pos(3));
                    int skyLight = Caller.entity(sky).world.getLightFor(LightType.SKY, Caller.pos(3));
                    return block+":"+skyLight+":"+Caller.reads;
                }
            }
        """)
        fun evaluate(api: Path,out: Path): String {
            compile(listOf(s),out,api)
            return URLClassLoader(arrayOf(out.toUri().toURL(),api.toUri().toURL()),ClassLoader.getPlatformClassLoader()).use {
                it.loadClass("fixture.Probe").getMethod("value",Boolean::class.javaPrimitiveType!!)
                    .invoke(null,true).toString()
            }
        }
        val control=evaluate(old,temp.resolve("before"))
        assertEquals("5:13:4",control)
        val pass=Forge1165LayerBrightnessPass(inputs)
        val original=Files.readString(s)
        val analysis=pass.analyze(project)
        assertEquals(2,analysis.changeCount,analysis.skipped.toString())
        assertEquals(original,Files.readString(s))
        val r=pass.apply(project)
        assertEquals(2,r.changeCount,r.skipped.toString())
        val after=Files.readString(s)
        assertTrue(after.contains("import net.minecraft.world.level.LightLayer;"),after)
        assertTrue(after.contains("level.getBrightness(LightLayer.BLOCK, Caller.pos(3))"),after)
        assertTrue(after.contains("level.getBrightness(LightLayer.SKY, Caller.pos(3))"),after)
        assertEquals(control,evaluate(next,temp.resolve("after")))
        assertEquals(0,pass.apply(project).changeCount)
    }

    @Test fun unpairedImportAndMissingTargetMemberAreRefused() {
        val old=api(false); api(true)
        val s=source(project.resolve("src/main/java"),"fixture.Other","""
            package fixture;
            import api.Caller;
            import net.minecraft.world.LightType;
            public class Other {
                LightType layer = LightType.SKY;
                public int query() { return Caller.entity(true).world.getLightFor(LightType.SKY, Caller.pos(3)); }
            }
        """)
        compile(listOf(s),temp.resolve("negative"),old)
        val original=Files.readString(s)
        val analysis=Forge1165LayerBrightnessPass(inputs).apply(project)
        assertEquals(0,analysis.changeCount)
        assertTrue(analysis.skipped.any { it.contains("additional or ambiguous") },analysis.skipped.toString())
        assertEquals(original,Files.readString(s))
        val mismatchRoot=temp.resolve("negative-api")
        api(false,root=mismatchRoot)
        api(true,bad=true,root=mismatchRoot)
        val mismatch=Forge1165LayerBrightnessPass(mismatchRoot).apply(project)
        assertEquals(0,mismatch.changeCount)
        assertTrue(mismatch.skipped.any { it.contains("target per-layer") },mismatch.skipped.toString())
        assertEquals(original,Files.readString(s))
    }
}

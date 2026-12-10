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

class Forge1165EntityBlockPositionTest {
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

    private fun api(target: Boolean, bad: Boolean = false, inputRoot: Path = inputs): Path {
        val role = if (target) "target" else "source"
        val pkg = if (target) "net.minecraft.world.entity" else "net.minecraft.entity"
        val pos = if (target) "net.minecraft.core.BlockPos" else "net.minecraft.util.math.BlockPos"
        val name = if (target) "blockPosition" else "getPosition"
        val src = temp.resolve(inputRoot.fileName.toString()+"-"+role+"-src")
        val files = listOf(
            source(src, pos, """
                package ${pos.substringBeforeLast('.')};
                public class BlockPos {
                    public static final BlockPos ZERO=new BlockPos(0);
                    public final int y;
                    public BlockPos(int y) { this.y=y; }
                }
            """),
            source(src,pkg+".Entity","""
                package $pkg;
                import $pos;
                public class Entity {
                    public final BlockPos cached=new BlockPos(-2);
                    public ${if (bad) "Object" else "BlockPos"} $name() { return cached; }
                }
            """),
            source(src,pkg+".LivingEntity","package $pkg; public class LivingEntity extends Entity {}"),
            source(src,"api.Source","""
                package api;
                import $pos;
                import $pkg.LivingEntity;
                public class Source {
                    public static final LivingEntity regular=new LivingEntity(), fake=new Special();
                    public static int count;
                    public static LivingEntity entity(boolean f) { count++; return f ? fake : regular; }
                    public static String describe(Object p) {
                        BlockPos pos=(BlockPos)p;
                        return pos.y+":"+(pos==regular.cached || pos==BlockPos.ZERO)+":"+count;
                    }
                    private static final class Special extends LivingEntity {
                        @Override public BlockPos $name() { return BlockPos.ZERO; }
                    }
                }
            """)
        )
        val classes=temp.resolve(inputRoot.fileName.toString()+"-"+role+"-classes")
        compile(files,classes)
        val receipts=Files.createDirectories(inputRoot.resolve("forge1165to1182"))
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

    @Test fun inheritedOrdinaryAndSpecialCachedIdentityRemainDistinct() {
        val old=api(false); val next=api(true)
        val f=source(project.resolve("src/main/java"),"fixture.Probe","""
            package fixture;
            import api.Source;
            public class Probe {
                public static String value(boolean fake) {
                    Source.count=0;
                    return Source.describe(Source.entity(/* exact receiver */ fake).getPosition());
                }
            }
        """)
        fun run(jar: Path,path: Path): List<String> {
            compile(listOf(f),path,jar)
            return URLClassLoader(arrayOf(path.toUri().toURL(),jar.toUri().toURL()),ClassLoader.getPlatformClassLoader()).use {
                val m=it.loadClass("fixture.Probe").getMethod("value",Boolean::class.javaPrimitiveType!!)
                listOf(m.invoke(null,false).toString(),m.invoke(null,true).toString())
            }
        }
        val original=run(old,temp.resolve("before"))
        assertEquals(listOf("-2:true:1","0:true:1"),original)
        val pass=Forge1165EntityBlockPositionPass(inputs)
        assertEquals(1,pass.analyze(project).changeCount)
        val actual=pass.apply(project)
        assertEquals(1,actual.changeCount,actual.skipped.toString())
        val output=Files.readString(f)
        assertTrue(output.contains("Source.entity(/* exact receiver */ fake).blockPosition()"),output)
        assertEquals(original,run(next,temp.resolve("after")))
        assertEquals(0,pass.apply(project).changeCount)
    }

    @Test fun refusesUnpairedAuthoredOverrideAndWrongTargetReturn() {
        val old=api(false); api(true)
        val f=source(project.resolve("src/main/java"),"fixture.Own","""
            package fixture;
            import net.minecraft.entity.Entity;
            import net.minecraft.util.math.BlockPos;
            public class Own extends Entity {
                @Override public BlockPos getPosition(){return BlockPos.ZERO;}
                public static Object check(Entity e){return e.getPosition();}
            }
        """)
        compile(listOf(f),temp.resolve("negative"),old)
        val prior=Files.readString(f)
        val p=Forge1165EntityBlockPositionPass(inputs)
        val reject=p.apply(project)
        assertEquals(0,reject.changeCount,reject.skipped.toString())
        assertTrue(reject.skipped.any { it.contains("block-position override") },reject.skipped.toString())
        assertEquals(prior,Files.readString(f))
        val mismatched = temp.resolve("input-with-wrong-target-abi")
        api(false, inputRoot = mismatched)
        api(true, bad = true, inputRoot = mismatched)
        val bad=Forge1165EntityBlockPositionPass(mismatched).apply(project)
        assertEquals(0,bad.changeCount)
        assertTrue(bad.skipped.any { it.contains("target block position getter") },bad.skipped.toString())
        assertEquals(prior,Files.readString(f))
    }
}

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

class Forge1165EntityFireSecondsTest {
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

    private fun api(target: Boolean, bad: Boolean = false): Path {
        val role=if (target) "target" else "source"
        val pkg=if (target) "net.minecraft.world.entity" else "net.minecraft.entity"
        val method=if (target) "setSecondsOnFire" else "setFire"
        val src=temp.resolve(role+"-src")
        val files=listOf(
            source(src,pkg+".Entity","""
                package $pkg;
                public class Entity {
                    public int ticks, protection;
                    public void $method(${if (bad) "long" else "int"} seconds) {
                        int n=(int) seconds*20;
                        if (this instanceof LivingEntity) n-=(int) Math.floor(n*protection*0.15f);
                        if (ticks<n) ticks=n;
                    }
                    public void setRemainingFireTicks(int ticks) { this.ticks=ticks; }
                }
            """),
            source(src,pkg+".LivingEntity","package $pkg; public class LivingEntity extends Entity {}"),
            source(src,"api.Caller","""
                package api;
                import $pkg.LivingEntity;
                public class Caller {
                  public static int trace;
                  public static final LivingEntity target=new LivingEntity();
                  public static LivingEntity entity(){trace=trace*10+1;return target;}
                  public static int level(){trace=trace*10+2;return 1;}
                }
            """)
        )
        val classes=temp.resolve(role+"-classes")
        compile(files,classes)
        val receipts=Files.createDirectories(inputs.resolve("forge1165to1182"))
        val jar=receipts.resolve(role+"-named.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { z ->
            Files.walk(classes).use { list ->
                list.filter { Files.isRegularFile(it) }.sorted().forEach { p ->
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

    @Test fun secondsRatioAndExistingBurnArePreservedWithOneArgumentEvaluation() {
        val old=api(false); val next=api(true)
        val f=source(project.resolve("src/main/java"),"fixture.NativeSeconds","""
            package fixture;
            import api.Caller;
            public class NativeSeconds {
                public static String probe(int existing, int protection) {
                    Caller.trace=0;
                    Caller.target.ticks=existing;
                    Caller.target.protection=protection;
                    Caller.entity().setFire(/* seconds, not ticks */ 5*Caller.level());
                    return Caller.target.ticks+":"+Caller.trace;
                }
            }
        """)
        fun exercise(sdk: Path, out: Path): List<String> {
            compile(listOf(f),out,sdk)
            return URLClassLoader(arrayOf(out.toUri().toURL(),sdk.toUri().toURL()),ClassLoader.getPlatformClassLoader()).use {
                val ty=Int::class.javaPrimitiveType!!
                val m=it.loadClass("fixture.NativeSeconds").getMethod("probe",ty,ty)
                listOf(m.invoke(null,0,0).toString(),m.invoke(null,0,2).toString(),m.invoke(null,130,2).toString())
            }
        }
        val before=exercise(old,temp.resolve("before"))
        assertEquals(listOf("100:12","70:12","130:12"),before)
        val p=Forge1165EntityFireSecondsPass(inputs)
        assertEquals(1,p.analyze(project).changeCount)
        val res=p.apply(project)
        assertEquals(1,res.changeCount,res.skipped.toString())
        val affected=Files.readString(f)
        assertTrue(affected.contains("Caller.entity().setSecondsOnFire(/* seconds, not ticks */ 5*Caller.level())"),affected)
        assertEquals(before,exercise(next,temp.resolve("after")))
        assertEquals(0,p.apply(project).changeCount)
    }

    @Test fun rejectsAuthoredOverrideAndWrongOverloadWhileNeverCallingRawTicksSetter() {
        val old=api(false); api(true)
        val f=source(project.resolve("src/main/java"),"fixture.OwnOverride","""
            package fixture;
            import net.minecraft.entity.Entity;
            public class OwnOverride extends Entity {
                @Override public void setFire(int s) { setRemainingFireTicks(s); }
                public static void apply(Entity e) { e.setFire(5); }
            }
        """)
        compile(listOf(f),temp.resolve("negative"),old)
        val p=Forge1165EntityFireSecondsPass(inputs)
        val before=Files.readString(f)
        val refusal=p.apply(project)
        assertEquals(0,refusal.changeCount)
        assertTrue(refusal.skipped.any { it.contains("fire override") },refusal.skipped.toString())
        assertEquals(before,Files.readString(f))
        api(true,bad=true)
        val mismatch=p.apply(project)
        assertEquals(0,mismatch.changeCount)
        assertTrue(mismatch.skipped.any { it.contains("target entity fire-seconds setter") },mismatch.skipped.toString())
        assertEquals(before,Files.readString(f))
    }
}

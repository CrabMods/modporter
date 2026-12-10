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

class Forge1165LastAttackTrackingTest {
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
        val r = if (target) "target" else "source"
        val pkg = if (target) "net.minecraft.world.entity" else "net.minecraft.entity"
        val member = if (target) "setLastHurtMob" else "setLastAttackedEntity"
        val src = temp.resolve(r+"-src")
        val files = listOf(
            source(src,pkg+".Entity","package $pkg; public class Entity { public int tick=41; }"),
            source(src,pkg+".LivingEntity","""
                package $pkg;
                public class LivingEntity extends Entity {
                    public LivingEntity last, revenge;
                    public int time;
                    public void $member(${if (bad) "LivingEntity" else "Entity"} e) {
                        last=e instanceof LivingEntity ? (LivingEntity)e : null; time=tick;
                    }
                    public void setLastHurtByMob(LivingEntity e) { revenge=e; }
                }
            """),
            source(src,"api.Caller","""
                package api;
                import $pkg.*;
                public class Caller {
                    public static int count;
                    public static final LivingEntity actor=new LivingEntity(), other=new LivingEntity();
                    public static LivingEntity receiver() { count=count*10+1; return actor; }
                    public static Entity argument(boolean living) {
                        count=count*10+2; return living ? other : new Entity();
                    }
                }
            """)
        )
        val classes=temp.resolve(r+"-classes")
        compile(files,classes)
        val receipts=Files.createDirectories(inputs.resolve("forge1165to1182"))
        val jar=receipts.resolve(r+"-named.jar")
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

    @Test fun preservesArgumentOneTimeOrderNonLivingClearAndOppositeField() {
        val old=api(false); val new=api(true)
        val f=source(project.resolve("src/main/java"),"sample.Use","""
            package sample;
            import api.Caller;
            public class Use {
                public static String record(boolean living) {
                    Caller.count=0;
                    Caller.actor.last=Caller.other;
                    Caller.actor.revenge=Caller.actor;
                    Caller.receiver().setLastAttackedEntity(/* exact other actor */ Caller.argument(living));
                    return (Caller.actor.last == Caller.other)+":"+(Caller.actor.revenge == Caller.actor)
                        +":"+Caller.actor.time+":"+Caller.count;
                }
            }
        """)
        fun check(api: Path, output: Path): List<String> {
            compile(listOf(f),output,api)
            return URLClassLoader(arrayOf(output.toUri().toURL(),api.toUri().toURL()),ClassLoader.getPlatformClassLoader()).use {
                val m=it.loadClass("sample.Use").getMethod("record",Boolean::class.javaPrimitiveType!!)
                listOf(m.invoke(null,true).toString(),m.invoke(null,false).toString())
            }
        }
        val expected=check(old,temp.resolve("original"))
        assertEquals(listOf("true:true:41:12","false:true:41:12"),expected)
        val p=Forge1165LastAttackTrackingPass(inputs)
        val unmodified=Files.readString(f)
        assertEquals(1,p.analyze(project).changeCount)
        assertEquals(unmodified,Files.readString(f))
        val result=p.apply(project)
        assertEquals(1,result.changeCount,result.skipped.toString())
        val out=Files.readString(f)
        assertTrue(out.contains("Caller.receiver().setLastHurtMob(/* exact other actor */ Caller.argument(living))"),out)
        assertEquals(expected,check(new,temp.resolve("migrated")))
        assertEquals(0,p.apply(project).changeCount)
    }

    @Test fun refusesAuthoredOverrideAndWrongTargetEntityDescriptor() {
        val old=api(false); api(true)
        val f=source(project.resolve("src/main/java"),"sample.OverrideTracking","""
            package sample;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.LivingEntity;
            public class OverrideTracking extends LivingEntity {
                @Override public void setLastAttackedEntity(Entity e) { time = 77; }
                public static void call(LivingEntity l, Entity e) { l.setLastAttackedEntity(e); }
            }
        """)
        compile(listOf(f),temp.resolve("negative"),old)
        val before=Files.readString(f)
        val p=Forge1165LastAttackTrackingPass(inputs)
        val rejected=p.apply(project)
        assertEquals(0,rejected.changeCount)
        assertTrue(rejected.skipped.any { it.contains("last-attack override") },rejected.skipped.toString())
        assertEquals(before,Files.readString(f))
        api(true,bad=true)
        val mismatch=p.apply(project)
        assertEquals(0,mismatch.changeCount)
        assertTrue(mismatch.skipped.any { it.contains("target last-attack tracking setter") },mismatch.skipped.toString())
        assertEquals(before,Files.readString(f))
    }
}

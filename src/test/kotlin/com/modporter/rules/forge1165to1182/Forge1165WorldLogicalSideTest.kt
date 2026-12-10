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

class Forge1165WorldLogicalSideTest {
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
        val getter = if (target) "isClientSide" else "isRemote"
        val member = if (bad) "different" else getter
        val src = temp.resolve(local+"-src")
        val files = listOf(
            source(src,wp+"."+world,"""
                package $wp;
                public class $world {
                    public final boolean $getter;
                    public $world(boolean side){this.$getter=side;}
                    public boolean $member(){return this.$getter;}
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
                public class Caller {
                    public static int reads;
                    public static LivingEntity entity(boolean s){reads++; return new LivingEntity(s);}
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

    @Test fun nativeLogicalSideKeepsBothDispatchesAndExactlyOncePerRead() {
        val old=api(false); val next=api(true)
        val s=source(project.resolve("src/main/java"),"fixture.Probe","""
            package fixture;
            import api.Caller;
            public class Probe {
                public static String value(boolean sky) {
                    Caller.reads=0;
                    int sensed=8;
                    if (!Caller.entity(/* retain */ sky).world.isRemote()) sensed += 100;
                    if (Caller.entity(sky).world.isRemote) sensed += 3;
                    return sensed+":"+Caller.reads;
                }
            }
        """)
        fun evaluate(api: Path,out: Path): List<String> {
            compile(listOf(s),out,api)
            return URLClassLoader(arrayOf(out.toUri().toURL(),api.toUri().toURL()),ClassLoader.getPlatformClassLoader()).use {
                val m=it.loadClass("fixture.Probe").getMethod("value",Boolean::class.javaPrimitiveType!!)
                listOf(m.invoke(null,false).toString(),m.invoke(null,true).toString())
            }
        }
        val control=evaluate(old,temp.resolve("before"))
        assertEquals(listOf("108:2","11:2"),control)
        val pass=Forge1165WorldLogicalSidePass(inputs)
        val original=Files.readString(s)
        assertEquals(2,pass.analyze(project).changeCount)
        assertEquals(original,Files.readString(s))
        val r=pass.apply(project)
        assertEquals(2,r.changeCount,r.skipped.toString())
        val after=Files.readString(s)
        assertTrue(after.contains("Caller.entity(/* retain */ sky).level.isClientSide()"),after)
        assertTrue(after.contains("Caller.entity(sky).level.isClientSide)"),after)
        assertEquals(control,evaluate(next,temp.resolve("after")))
        assertEquals(0,pass.apply(project).changeCount)
    }

    @Test fun unpairedTargetAndAuthoredShadowDoNotRetargetUnknownFields() {
        val old=api(false); api(true)
        val s=source(project.resolve("src/main/java"),"fixture.Visibility","""
            package fixture;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            import api.Caller;
            public class Visibility extends Entity {
                final World level = new World(true);
                public Visibility(){super(false);}
                public static boolean probe() { return Caller.entity(false).world.isRemote(); }
            }
        """)
        compile(listOf(s),temp.resolve("negative"),old)
        val original=Files.readString(s)
        val p=Forge1165WorldLogicalSidePass(inputs)
        val reject=p.apply(project)
        assertEquals(0,reject.changeCount)
        assertTrue(reject.skipped.any { it.contains("hides or overrides") },reject.skipped.toString())
        assertEquals(original,Files.readString(s))
        val mismatchRoot=temp.resolve("negative-api")
        api(false,root=mismatchRoot)
        api(true,bad=true,root=mismatchRoot)
        val mismatch=Forge1165WorldLogicalSidePass(mismatchRoot).apply(project)
        assertEquals(0,mismatch.changeCount)
        assertTrue(mismatch.skipped.any { it.contains("target logical-side") },mismatch.skipped.toString())
        assertEquals(original,Files.readString(s))
    }
    @Test fun authoredSideOverloadAndIndependentWorldGenLikeSelectorStayUntouched() {
        val old=api(false); api(true)
        val s=source(project.resolve("src/main/java"),"fixture.Other","""
            package fixture;
            import api.Caller;
            public class Other {
                static class Custom {
                    public Custom world=this;
                    public boolean isRemote=false;
                    public boolean isRemote(){return true;}
                    public boolean isRemote(int v){return v>0;}
                }
                public boolean check(Custom other) {
                    return other.world.isRemote() || other.world.isRemote || other.world.isRemote(2)
                         || Caller.entity(false).world.isRemote();
                }
            }
        """)
        compile(listOf(s),temp.resolve("unrelated"),old)
        val result=Forge1165WorldLogicalSidePass(inputs).apply(project)
        assertEquals(1,result.changeCount,result.skipped.toString())
        val changed=Files.readString(s)
        assertTrue(changed.contains("other.world.isRemote() || other.world.isRemote || other.world.isRemote(2)"),changed)
        assertTrue(changed.contains("Caller.entity(false).level.isClientSide()"),changed)
    }
}

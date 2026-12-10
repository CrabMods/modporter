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

class Forge1165EntityPositionAxisTest {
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

    private fun api(target: Boolean, yFinal: Boolean = true): Path {
        val side=if (target) "target" else "source"
        val pkg=if (target) "net.minecraft.world.entity" else "net.minecraft.entity"
        val name=if (target) "get" else "getPos"
        val player=if (target) "Player" else "PlayerEntity"
        val src=temp.resolve(side+"-src")
        val files=listOf(
            source(src,pkg+".Entity","""
                package $pkg;
                public class Entity {
                    public final double ${name}X(){return 43.0;}
                    public ${if (yFinal) "final" else ""} double ${name}Y(){return -1.625;}
                    public final double ${name}Z(){return 37.5;}
                    public double ${name}Y(double scale){return 700.0*scale;}
                }
            """),
            source(src,pkg+".LivingEntity","package $pkg; public class LivingEntity extends Entity {}"),
            source(src,pkg+".player."+player,"package $pkg.player; public class $player extends $pkg.LivingEntity {}"),
            source(src,"api.Carrier","""
                package api;
                import $pkg.LivingEntity;
                import $pkg.player.$player;
                public class Carrier {
                    public static int count;
                    public static LivingEntity one(){count++;return new LivingEntity();}
                    public static $player player(){count++;return new $player();}
                }
            """)
        )
        val classes=temp.resolve(side+"-classes")
        compile(files,classes)
        val receipt=Files.createDirectories(inputs.resolve("forge1165to1182"))
        val jar=receipt.resolve(side+"-named.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { z ->
            Files.walk(classes).use { paths ->
                paths.filter { Files.isRegularFile(it) }.sorted().forEach { x ->
                    z.putNextEntry(JarEntry(classes.relativize(x).toString()))
                    Files.copy(x,z)
                    z.closeEntry()
                }
            }
        }
        Files.writeString(jar.resolveSibling(jar.fileName.toString()+".sha256"),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar))))
        return jar
    }

    @Test fun axisReadPreservesCastEvaluationAndArgumentFreeDescriptor() {
        val a=api(false); val b=api(true)
        val s=source(project.resolve("src/main/java"),"fixture.OnlyAxes","""
            package fixture;
            import api.Carrier;
            public class OnlyAxes {
                public static String sample() {
                    int altitude=(int) Carrier.player().getPosY();
                    double x=Carrier.one().getPosX(), z=Carrier.one().getPosZ();
                    return altitude+":"+x+":"+z+":"+Carrier.count;
                }
            }
        """)
        fun run(jar: Path, z: Path): Any {
            compile(listOf(s),z,jar)
            return URLClassLoader(arrayOf(z.toUri().toURL(),jar.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use {
                it.loadClass("fixture.OnlyAxes").getMethod("sample").invoke(null)
            }
        }
        val control=run(a,temp.resolve("before"))
        assertEquals("-1:43.0:37.5:3",control)
        val p=Forge1165EntityPositionAxisPass(inputs)
        val before=Files.readString(s)
        assertEquals(3,p.analyze(project).changeCount)
        assertEquals(before,Files.readString(s))
        val result=p.apply(project)
        assertEquals(3,result.changeCount,result.skipped.toString())
        val after=Files.readString(s)
        assertTrue(after.contains("(int) Carrier.player().getY()"),after)
        assertEquals(control,run(b,temp.resolve("after")))
        assertEquals(0,p.apply(project).changeCount)
    }

    @Test fun nonFinalTargetDeclarationsAndScaledOverloadsStayUnchanged() {
        val old=api(false); api(true,yFinal=false)
        val s=source(project.resolve("src/main/java"),"fixture.Opaque","""
            package fixture;
            import api.Carrier;
            class Opaque {
                double getPosY() { return -2; }
                double unrelated(){return this.getPosY();}
                double oldY(){return Carrier.one().getPosY();}
                double scaled(){return Carrier.one().getPosY(0.5);}
                double oldX(){return Carrier.one().getPosX();}
            }
        """)
        compile(listOf(s),temp.resolve("negative"),old)
        val p=Forge1165EntityPositionAxisPass(inputs)
        val result=p.apply(project)
        assertEquals(1,result.changeCount,result.skipped.toString())
        assertTrue(result.skipped.any { it.contains("lacks exact axis getPosY") },result.skipped.toString())
        val after=Files.readString(s)
        assertTrue(after.contains("return Carrier.one().getX()"),after)
        assertTrue(after.contains("return Carrier.one().getPosY()"),after)
        assertTrue(after.contains("return Carrier.one().getPosY(0.5)"),after)
        assertTrue(after.contains("return this.getPosY()"),after)
    }
}

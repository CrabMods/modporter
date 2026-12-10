package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.function.Supplier
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1165NativeArmorValueTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.entity.LivingEntity"
    private val next = "net.minecraft.world.entity.LivingEntity"

    private fun source(root: Path, fqcn: String, text: String): Path {
        val file = root.resolve(fqcn.replace('.', '/') + ".java")
        Files.createDirectories(file.parent)
        return Files.writeString(file, text.trimIndent())
    }

    private fun compile(files: List<Path>, where: Path, api: Path? = null) {
        Files.createDirectories(where)
        val args = listOf("--release", "17", "-d", where.toString()) +
            (if (api == null) emptyList() else listOf("-cp", api.toString())) + files.map(Path::toString)
        val error = ByteArrayOutputStream()
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, error, *args.toTypedArray()), error.toString())
    }

    private fun library(new: Boolean, incorrect: Boolean = false): Path {
        val role = if (new) "target" else "source"
        val owner = if (new) next else old
        val name = owner.substringAfterLast('.')
        val root = temp.resolve("fixture/" + role)
        val member = if (new) "getArmorValue" else "getTotalArmorValue"
        val f = source(root, owner, """
            package ${owner.substringBeforeLast('.')};
            public class $name {
                private final double measured;
                public $name(double measured) { this.measured = measured; }
                public ${if (incorrect) "double" else "int"} $member() { return (int) Math.floor(measured); }
            }
        """)
        val accessor = source(root, "api.Fixture", """
            package api;
            import $owner;
            public class Fixture {
                public static int calls;
                public static LivingEntity entity(double x) { calls++; return new LivingEntity(x); }
            }
        """)
        val nativeClasses = root.resolve("classes")
        compile(listOf(f, accessor), nativeClasses)
        val dir = Files.createDirectories(temp.resolve("inputs/forge1165to1182"))
        val jar = dir.resolve(role + "-named.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { zip ->
            Files.walk(nativeClasses).use { paths ->
                paths.filter { Files.isRegularFile(it) }.sorted().forEach { x ->
                    zip.putNextEntry(JarEntry(nativeClasses.relativize(x).toString()))
                    Files.copy(x, zip)
                    zip.closeEntry()
                }
            }
        }
        Files.writeString(jar.resolveSibling(jar.fileName.toString() + ".sha256"),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar))))
        return jar
    }

    @Test fun exactIntegerArmorKeepsReceiverArgumentsAndFloatCallerLogic() {
        val oldJar=library(false); val newJar=library(true)
        val project=temp.resolve("project")
        val f=source(project.resolve("src/main/java"),"demo.Sample", """
            package demo;
            import api.Fixture;
            public class Sample {
                public static String read(double x) {
                    Fixture.calls=0;
                    int nativeInteger=Fixture.entity(/* retain */ x).getTotalArmorValue();
                    return nativeInteger + ":" + Fixture.calls + ":" + (x % 1);
                }
            }
        """)
        fun invoke(api: Path, output: Path): List<String> {
            compile(listOf(f), output, api)
            return URLClassLoader(arrayOf(output.toUri().toURL(),api.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use {
                val m=it.loadClass("demo.Sample").getMethod("read",Double::class.javaPrimitiveType!!)
                listOf(m.invoke(null,7.5).toString(),m.invoke(null,-1.5).toString())
            }
        }
        val expected=invoke(oldJar,temp.resolve("before"))
        assertEquals(listOf("7:1:0.5","-2:1:-0.5"),expected)
        val pass=Forge1165NativeArmorValuePass(temp.resolve("inputs"))
        val before=Files.readString(f)
        assertEquals(1,pass.analyze(project).changeCount)
        assertEquals(before,Files.readString(f))
        val result=pass.apply(project)
        assertEquals(1,result.changeCount,result.skipped.toString())
        val after=Files.readString(f)
        assertTrue(after.contains("Fixture.entity(/* retain */ x).getArmorValue()"),after)
        assertTrue(after.contains("x % 1"),after)
        assertEquals(expected,invoke(newJar,temp.resolve("after")))
        assertEquals(0,pass.apply(project).changeCount)
    }

    @Test fun refusesDynamicOverrideAndIncorrectTargetDescriptor() {
        val oldJar=library(false); library(true)
        val project=temp.resolve("project")
        val f=source(project.resolve("src/main/java"),"demo.Refuse", """
            package demo;
            import net.minecraft.entity.LivingEntity;
            public class Refuse extends LivingEntity {
                public Refuse() { super(2.7); }
                @Override public int getTotalArmorValue() { return 77; }
                static int probe(LivingEntity e) { return e.getTotalArmorValue(); }
            }
        """)
        compile(listOf(f),temp.resolve("negative"),oldJar)
        val pass=Forge1165NativeArmorValuePass(temp.resolve("inputs"))
        val original=Files.readString(f)
        assertEquals(0,pass.apply(project).changeCount)
        assertEquals(original,Files.readString(f))
        library(true,incorrect=true)
        val result=pass.apply(project)
        assertEquals(0,result.changeCount)
        assertTrue(result.skipped.any { it.contains("target integer armor accessor") },result.skipped.toString())
        assertEquals(original,Files.readString(f))
    }
}

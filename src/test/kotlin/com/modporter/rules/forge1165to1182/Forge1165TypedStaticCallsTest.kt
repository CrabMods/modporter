package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1165TypedStaticCallsTest {
    @TempDir lateinit var temp: Path

    // The JDK compiles these two tiny declarations to exercise the real symbol solver.
    // They are test fixtures only, never written to the project or substituted for game inputs.
    private fun api(name: String, fqcn: String, body: String): Path {
        val root = Files.createDirectories(temp.resolve("fixtures").resolve(name))
        val p = root.resolve(fqcn.replace('.', '/') + ".java")
        Files.createDirectories(p.parent)
        Files.writeString(p, "package " + fqcn.substringBeforeLast('.') + "; public final class " +
            fqcn.substringAfterLast('.') + " { " + body + " }")
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", root.toString(), p.toString()))
        val dir = Files.createDirectories(temp.resolve("inputs/forge1165to1182"))
        val jar = dir.resolve(name + ".jar")
        val entry = fqcn.replace('.', '/') + ".class"
        JarOutputStream(Files.newOutputStream(jar)).use { stream ->
            stream.putNextEntry(JarEntry(entry))
            Files.copy(root.resolve(entry), stream)
            stream.closeEntry()
        }
        Files.writeString(dir.resolve(name + ".jar.sha256"),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar))))
        return jar
    }

    private val old = "net.minecraft.util.math.MathHelper"
    private val target = "net.minecraft.util.Mth"
    private val good = "public static float clamp(float v, float l, float u) { return v; }"

    private fun source(name: String, body: String): Path {
        val dir = Files.createDirectories(temp.resolve("project/src/main/java/demo"))
        return Files.writeString(dir.resolve(name + ".java"), "package demo;\n" + body.trimIndent() + "\n")
    }

    @Test fun `moves only exact static overload and keeps source spelling around it`() {
        api("source-named", old, good + " public static long clamp(long v, long l, long u) { return v; }")
        api("target-named", target, good)
        val a = source("A", """
            import net.minecraft.util.math.MathHelper;
            class A { float f(float v) { return MathHelper.clamp(v, /* lower */ 0f, 1f); } }
        """)
        val b = source("B", """
            class B {
              static float clamp(float v,float l,float u) { return v; }
              float f() { return B.clamp(1f, 2f, 3f); }
              long i() { return net.minecraft.util.math.MathHelper.clamp(1L, 2L, 3L); }
            }
        """)
        val engine = Forge1165TypedStaticCallsPass(temp.resolve("inputs"))
        val project = temp.resolve("project")
        val aBefore = Files.readString(a)
        val bBefore = Files.readString(b)
        val plan = engine.analyze(project)
        assertEquals(1, plan.changeCount, plan.errors.toString())
        assertEquals(aBefore, Files.readString(a))
        val applied = engine.apply(project)
        assertEquals(1, applied.changeCount, applied.errors.toString())
        assertTrue(Files.readString(a).contains("net.minecraft.util.Mth.clamp(v, /* lower */ 0f, 1f)"))
        assertFalse(Files.readString(a).contains("import net.minecraft.util.math.MathHelper"))
        assertEquals(bBefore, Files.readString(b))
        assertEquals(0, engine.apply(project).changeCount)
    }

    @Test fun `retains imported source owner if old references remain and rejects wrong target kind`() {
        api("source-named", old, good + " public static long clamp(long v, long l, long u) { return v; }")
        api("target-named", target, good)
        val a = source("A", """
            import net.minecraft.util.math.MathHelper;
            class A {
              float f() { return MathHelper.clamp(1f, 2f, 3f); }
              long i() { return MathHelper.clamp(1L, 2L, 3L); }
            }
        """)
        val project = temp.resolve("project")
        val engine = Forge1165TypedStaticCallsPass(temp.resolve("inputs"))
        val before = Files.readString(a)
        assertEquals(0, engine.apply(project).changeCount)
        assertTrue(engine.apply(project).skipped.any { it.contains("unported use") })
        assertEquals(before, Files.readString(a))
        api("target-named", target, good.replace("static ", ""))
        assertEquals(0, engine.apply(project).changeCount)
        assertEquals(before, Files.readString(a))
        Files.writeString(temp.resolve("inputs/forge1165to1182/target-named.jar.sha256"), "0".repeat(64))
        assertTrue(engine.apply(project).errors.any { it.contains("SHA-256 mismatch") })
    }
}

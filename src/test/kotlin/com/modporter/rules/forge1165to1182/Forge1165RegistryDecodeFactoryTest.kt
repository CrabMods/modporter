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

class Forge1165RegistryDecodeFactoryTest {
    @TempDir lateinit var temp: Path

    private val api = RegistryDecodeFactoryEdge("sdk.Registry", "register",
        "(Lsdk/Stat;Ljava/lang/Class;)V", "(Lsdk/Stat;Ljava/lang/Class;Ljava/util/function/Function;)V",
        "sdk.Stat", "sdk.Legacy")
    private val oldBuffer = "PacketBuffer"
    private val newBuffer = "FriendlyByteBuf"

    private fun source(root: Path, owner: String, text: String): Path {
        val file = root.resolve(owner.replace('.', '/') + ".java")
        Files.createDirectories(file.parent)
        return Files.writeString(file, text.trimIndent())
    }

    private fun compile(sources: List<Path>, out: Path, api: Path? = null) {
        Files.createDirectories(out)
        val args = listOf("--release", "17", "-d", out.toString()) +
            (if (api == null) emptyList() else listOf("-cp", api.toString())) + sources.map(Path::toString)
        val stderr = java.io.ByteArrayOutputStream()
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, stderr, *args.toTypedArray()),
            stderr.toString())
    }

    /** ABI-only in-process unit-test fixtures; no fixture is passed as a genuine Forge/TCon artifact. */
    private fun classpath(target: Boolean): Path {
        val folder = if (target) "target" else "source"
        val buffer = if (target) newBuffer else oldBuffer
        val fixture = Files.createDirectories(temp.resolve("fixture").resolve(folder))
        val files = arrayListOf(
            source(fixture, "io.netty.buffer.ByteBuf", "package io.netty.buffer; public class ByteBuf {}"),
            source(fixture, "net.minecraft.network." + buffer, """
                package net.minecraft.network;
                import io.netty.buffer.ByteBuf;
                public final class $buffer {
                    public int readInt() { return 0; }
                    public float readFloat() { return 0; }
                    public ByteBuf writeInt(int value) { return null; }
                    public ByteBuf writeFloat(float value) { return null; }
                }
            """),
            source(fixture, "sdk.Stat", if (target) """
                package sdk; import net.minecraft.network.FriendlyByteBuf;
                public interface Stat { void encode(FriendlyByteBuf b); }
            """ else "package sdk; public interface Stat extends Legacy {}"),
            source(fixture, "sdk.Registry", if (target) """
                package sdk; import java.util.function.Function; import net.minecraft.network.FriendlyByteBuf;
                public interface Registry {
                    void register(Stat d, Class<?> type, Function<FriendlyByteBuf, ? extends Stat> f);
                    void register(Stat d, Class<?> type, Function<FriendlyByteBuf, ? extends Stat> f, String fallback);
                }
            """ else "package sdk; public interface Registry { void register(Stat d, Class<?> type); }")
        )
        if (!target) files.add(source(fixture, "sdk.Legacy", """
            package sdk; import net.minecraft.network.PacketBuffer;
            public interface Legacy { void encode(PacketBuffer b); void decode(PacketBuffer b); }
        """))
        val classes = fixture.resolve("classes")
        compile(files, classes)
        val dest = Files.createDirectories(temp.resolve("inputs/forge1165to1182")).resolve(folder + "-named.jar")
        JarOutputStream(Files.newOutputStream(dest)).use { jar ->
            Files.walk(classes).use { paths -> paths.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                jar.putNextEntry(JarEntry(classes.relativize(file).toString()))
                Files.copy(file, jar)
                jar.closeEntry()
            } }
        }
        Files.writeString(dest.resolveSibling(dest.fileName.toString() + ".sha256"),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(dest))))
        return dest
    }

    private fun projectSource(name: String, typed: String = "int", member: String = "Int", escaped: Boolean = false) =
        source(temp.resolve("project/src/main/java"), "demo." + name, """
            package demo;
            import sdk.Stat;
            import net.minecraft.network.PacketBuffer;
            public class $name implements Stat {
                public static final $name DEFAULT = new $name();
                public $name() {}
                private $typed field;
                @Override public void encode(PacketBuffer buf) { buf.write$member(this.field); }
                @Override public void decode(PacketBuffer buf) {
                    // Keep the author's read and wire order.
                    this.field = buf.read$member();
                    ${if (escaped) "Object escaped = buf;" else ""}
                }
            }
        """)

    private fun registration(more: Boolean = false) =
        source(temp.resolve("project/src/main/java"), "demo.Registration", """
            package demo;
            import sdk.Registry;
            public class Registration {
                public void init(Registry r) {
                    r.register(A.DEFAULT, A.class);
                    ${if (more) "r.register(B.DEFAULT, B.class);" else ""}
                }
            }
        """)

    @Test fun `two registrations keep metadata and decoder bodies and compile against new API`() {
        val old = classpath(false)
        val target = classpath(true)
        val a = projectSource("A")
        val b = projectSource("B", "float", "Float")
        val r = registration(true)
        compile(listOf(a, b, r), temp.resolve("before"), old)
        val p = temp.resolve("project")
        val pass = Forge1165RegistryDecodeFactoryPass(temp.resolve("inputs"), listOf(api))
        val originals = listOf(a, b, r).associateWith { Files.readString(it) }
        val preview = pass.analyze(p)
        assertEquals(8, preview.changeCount, preview.skipped.toString())
        assertEquals(originals, originals.keys.associateWith { Files.readString(it) })
        val result = pass.apply(p)
        assertEquals(8, result.changeCount, result.skipped.toString())
        val aText = Files.readString(a)
        assertTrue(aText.contains("this.field = buf.readInt();"))
        assertTrue(aText.contains("// Keep the author's read and wire order."))
        assertTrue(aText.contains("result.decode(buffer);"))
        assertTrue(Files.readString(b).contains("this.field = buf.readFloat();"))
        assertTrue(Files.readString(r).contains("A.DEFAULT, A.class, A::modporterDecodeRegisteredValue"))
        assertTrue(Files.readString(r).contains("B.DEFAULT, B.class, B::modporterDecodeRegisteredValue"))
        assertFalse(aText.contains("import net.minecraft.network.PacketBuffer;"))
        compile(listOf(a, b, r), temp.resolve("after"), target)
        assertEquals(0, pass.apply(p).changeCount)
    }

    @Test fun `unclosed buffer escape preserves all registration and source originals`() {
        classpath(false)
        classpath(true)
        val a = projectSource("A", escaped = true)
        val r = registration()
        val originals = listOf(a, r).associateWith { Files.readString(it) }
        val pass = Forge1165RegistryDecodeFactoryPass(temp.resolve("inputs"), listOf(api))
        val result = pass.apply(temp.resolve("project"))
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { it.contains("Buffer escapes") }, result.skipped.toString())
        assertEquals(originals, originals.keys.associateWith { Files.readString(it) })
    }
}

package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportTagScalarTest {
    @TempDir lateinit var root: Path
    private val pass = BackportIdentifierPass()
    private fun write(file: String, text: String): Path {
        val path = root.resolve("src/main/java").resolve(file)
        Files.createDirectories(path.parent)
        return Files.writeString(path, text)
    }

    private val scalar = """
        package example;
        import net.minecraft.nbt.LongTag;
        import example.api.Surface;
        public final class Span {
            static Surface project(LongTag payload) { return Surface.capture(payload.value()); }
        }
    """.trimIndent()
    private val location = "example/Span.java"

    @Test fun perReceiverNotGlobalAndEachWidthOnce() {
        val native = listOf("Byte", "Short", "Int", "Long", "Float", "Double", "String")
        val fixture = buildString {
            appendLine("package example;")
            for (name in native) appendLine("import net.minecraft.nbt." + name + "Tag;")
            appendLine("import external.OtherTag;")
            appendLine("public final class Span {")
            for (name in native) {
                val type = if (name == "String") name else name.lowercase()
                appendLine("    static " + type + " pass(" + name + "Tag t) { /* 🍵 */\treturn t /*x*/ .value( ); }")
            }
            appendLine("""    static Object pass(OtherTag t) { return t.value(); }""")
            appendLine("""    String notCode = "t.value()"; // t.value()""")
            appendLine("}")
        }.replace("\n", "\r\n")
        val path = write(location, fixture)
        val expected = native.fold(fixture) { src, type -> src.replaceFirst(".value( );", ".getAs" + type + "( );") }
        val plan = pass.analyze(root)
        assertEquals(emptyList(), plan.errors)
        assertEquals(Confidence.HIGH, plan.changes.single().confidence)
        assertEquals("backport-native-tag-scalar", plan.notes.single().section)
        assertEquals(fixture, Files.readString(path))
        assertEquals(expected, plan.changes.single().after)
        assertEquals(plan, pass.apply(root))
        assertEquals(expected, Files.readString(path))
        assertTrue(pass.analyze(root).changes.isEmpty())
    }

    @Test fun singleFactoryWithUnrelatedMixin() {
        write(location, scalar)
        write("other/Hook.java", "package other; @Mixin(value = {World.class, unrelated.Box.class}) interface Hook {}")
        val plan = pass.analyze(root)
        assertEquals(emptyList(), plan.errors)
        assertEquals(scalar.replace("payload.value()", "payload.getAsLong()"), plan.changes.single().after)
    }

    @Test fun noOtherReceiverOrContext() {
        for (text in listOf(
            scalar.replace("net.minecraft.nbt.", "other."),
            scalar.replace("nbt.LongTag;", "nbt.*;"),
            scalar.replace("LongTag", "NumericTag"),
            scalar.replace("LongTag", "LongArrayTag"),
            scalar.replace("LongTag payload", "Object payload"),
            scalar.replace("LongTag payload", "LongTag... payload"),
            scalar.replace("payload.value()", "local.value()"),
            scalar.replace("payload.value()", "payload.value(4)"),
            scalar.replace("payload.value()", "payload.<X>value()"),
            scalar.replace("payload.value()", "() -> payload.value()"),
            scalar.replace("payload.value()", "payload::value"),
            scalar.replace("payload.value()", "payload.child().value()"),
            scalar.replace("payload.value()", "(long)payload.value()"),
            scalar.replace("payload.value()", "payload.value(), payload.value()"),
            scalar.replace("return Surface", "payload = foreign(); return Surface"),
            scalar.replace("return Surface", "if (true) return Surface"),
            scalar.replace("Surface.capture(", "sideEffect().capture("),
            scalar.replace("Surface.capture(", "payload.capture("),
            scalar.replace("class Span", "class Span extends Base"),
            scalar.replace("static Surface", "Surface"),
            scalar.replace("static Surface", "static <LongTag> Surface"),
            scalar.replace("public final", "abstract"),
            scalar.replace("class Span {", "class Span { class LongTag {}"),
            scalar.replace("class Span {", "class Span { static class Nested {") + "}",
            scalar.replace("import example.api.Surface;", "import static example.api.Surface.*;"),
            scalar + "\n// \\u0076"
        )) {
            val file = write(location, text)
            assertTrue(pass.apply(root).changes.isEmpty(), text)
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun noProjectReplacementsOrUnboundWeaving() {
        val f = write(location, scalar)
        for (foreign in listOf(
            "package net.minecraft.nbt; public class LongTag {}",
            "package other; class Span {}",
            "package other; class net {}",
            "package net; class minecraft {}",
            "package other; class X { static class net {} }",
            "package other; @Mixin(LongTag.class) class Hook {}",
            "package other; @Mixin(net.minecraft.nbt.NumericTag.class) class Hook {}",
            "package other; @Mixin(targets = NAME) class Hook {}",
            "package other; @Mixin(value = {Something.class, example.Span.class}) class Hook {}"
        )) {
            write("other/Hook.java", foreign)
            val plan = pass.apply(root)
            assertTrue(plan.errors.isNotEmpty(), foreign)
            assertTrue(plan.changes.isEmpty(), foreign)
            assertEquals(scalar, Files.readString(f))
        }
    }

    @Test fun transformationAndForeignSourceRootsNeedReview() {
        val path = write(location, scalar)
        for (target in listOf("main/resources/META-INF/accesstransformer.cfg", "main/resources/a.accesswidener",
            "main/resources/META-INF/coremods.json", "test/java/other/X.java", "main/kotlin/X.kt",
            "main/resources/META-INF/neoforge.mods.toml")) {
            val artifact = root.resolve("src/" + target)
            Files.createDirectories(artifact.parent)
            Files.writeString(artifact, if (target.endsWith("java")) "package other; class X {}" else "[[accessTransformers]]")
            val plan = pass.apply(root)
            assertTrue(plan.errors.isNotEmpty(), target)
            assertEquals(scalar, Files.readString(path))
            Files.delete(artifact)
        }
    }

    @Test fun nativeUnwrapIsNotOrdinaryAdd() {
        val input = scalar.replace("import example", "import net.minecraft.nbt.ListTag;\nimport example")
            .replace("class Span {", "class Span { void write() { ListTag out = new ListTag(); out.addAndUnwrap(next()); }")
        val path = write(location, input)
        val plan = pass.apply(root)
        assertEquals(input, Files.readString(path))
        assertTrue(plan.errors.single().contains("addAndUnwrap"))
        assertEquals(input.replace("payload.value()", "payload.getAsLong()"), plan.changes.single().after)
        val other = input.replace("ListTag out = new ListTag()", "Other out = new Other()")
        write(location, other)
        assertTrue(pass.analyze(root).errors.isEmpty())
    }
}

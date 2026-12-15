package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportTagSwitchTest {
    @TempDir lateinit var root: Path
    private val input get() = root.resolve("src/main/java/probe/Decode.java")
    private val tags = listOf("End", "Byte", "Short", "Int", "Long", "Float", "Double",
        "ByteArray", "String", "List", "Compound", "IntArray", "LongArray").map { it + "Tag" }
    private val original = buildString {
        appendLine("package probe;")
        appendLine("import net.minecraft.nbt.Tag;")
        tags.forEach { appendLine("import net.minecraft.nbt.$it;") }
        appendLine("final class Decode {")
        appendLine("    static int dispatch(Tag input) {")
        appendLine("        return switch (input) {")
        tags.forEachIndexed { i, t -> appendLine("            case $t v -> $i;") }
        appendLine("            // extra } and case EndTag in a comment")
        appendLine("        };")
        appendLine("    }")
        appendLine("}")
    }
    private val arm = "default -> throw new MatchException(null, null);"
    private fun put(text: String) {
        Files.createDirectories(input.parent)
        Files.writeString(input, text)
    }
    private fun untouched(text: String) {
        assertTrue(text != original)
        put(text)
        val result = BackportIdentifierPass().apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(result.changes.isEmpty(), result.changes.toString())
        assertEquals(text, Files.readString(input))
    }

    @Test fun `old open interface gets the compiler fallback without moving authored arms`() {
        for (nl in listOf("\n", "\r\n")) {
            val before = original.replace("\n", nl)
            put(before)
            val preview = BackportIdentifierPass().analyze(root)
            assertTrue(preview.errors.isEmpty(), preview.errors.toString())
            assertEquals(before, Files.readString(input))
            val expected = before.replace("import net.minecraft.nbt.Tag;",
                "import java.lang.MatchException;" + nl + "import net.minecraft.nbt.Tag;")
                .replace("        };", "            $arm" + nl + "        };")
            assertEquals(expected, preview.changes.single().after)
            val applied = BackportIdentifierPass().apply(root)
            assertEquals(preview.changes, applied.changes)
            assertEquals(expected, Files.readString(input))
            assertTrue(BackportIdentifierPass().analyze(root).changes.isEmpty())
        }
    }

    @Test fun `two switches reverse order same owner one import no synthesized null`() {
        val method = original.substringAfter("final class Decode {").substringBeforeLast("}")
        val second = method.replace("dispatch", "other").replace("case ByteTag v -> 1;", "case PLACEHOLDER v -> 1;")
            .replace("case ShortTag v -> 2;", "case ByteTag v -> 2;")
            .replace("case PLACEHOLDER v -> 1;", "case ShortTag v -> 1;")
        put(original.substringBeforeLast("}") + second + "}")
        val actual = BackportIdentifierPass().apply(root).changes.single().after
        assertEquals(2, actual.split(arm).size - 1)
        assertEquals(1, actual.split("import java.lang.MatchException;").size - 1)
        assertTrue("case null" !in actual)
    }

    @Test fun `all thirteen are required even with the same arm count`() {
        for (type in tags) {
            untouched(original.lines().filterNot { "case $type v" in it }.joinToString("\n"))
            untouched(original.replace("case $type v", "case Other v"))
            untouched(original.replace("case $type v ->", "case $type v when ok(v) ->"))
        }
        untouched(original.replace("case EndTag v", "case FloatTag v"))
        untouched(original.replace("case EndTag v", "case null"))
        untouched(original.replace("case EndTag v -> 0;", "case EndTag v -> { yield 0; }"))
        untouched(original.replace("case EndTag v -> 0;", "default -> 0;"))
        untouched(original.replace("case EndTag v -> 0;", "case EndTag v -> 0; default -> 51;"))
    }

    @Test fun `never bind a shadowed type selector or fallback`() {
        for (type in tags + "Tag") {
            untouched(original.replace("import net.minecraft.nbt.$type;", "import other.$type;"))
        }
        for (before in listOf(
            original.replace("package probe;", "package net.minecraft.nbt;"),
            original.replace("final class Decode", "final class Decode<Tag>"),
            original.replace("final class Decode", "final class Decode extends Base"),
            original.replace("final class Decode", "final class Decode implements Marker"),
            original.replace("dispatch(Tag input)", "dispatch(Tag... input)"),
            original.replace("dispatch(Tag input)", "dispatch(Tag input, Tag other)"),
            original.replace("static int dispatch", "int dispatch"),
            original.replace("switch (input)", "switch (resolve(input))"),
            original.replace("switch (input)", "switch (other)"),
            original.replace("Tag input", "Other input"),
            original.replace("final class Decode {", "final class Decode { static class Tag {}"),
            original.replace("final class Decode {", "final class Decode { class LongTag {}"),
            original.replace("package probe;", "package probe; import other.MatchException;"),
            original.replace("package probe;", "package probe; import static util.Types.*;"),
            original.replace("package probe;", "package probe; import other.*;")
        )) untouched(before)
    }

    @Test fun `one-line switch with a non-ascii comment and earlier tab`() {
        val text = original.substringBefore("// extra").replace("\n", " ") + " /* λ 🐢 */\t}; } }"
        put(text)
        val actual = BackportIdentifierPass().apply(root).changes.single().after
        assertTrue("/* λ 🐢 */\t $arm };" in actual)
    }

    @Test fun `foreign project definitions cannot stand in for native declarations`() {
        put(original)
        for ((pkg, type) in listOf("net" to "minecraft", "net.minecraft" to "nbt",
            "net.minecraft.nbt" to "Tag", "net.minecraft.nbt" to "CompoundTag", "java.lang" to "MatchException")) {
            Files.writeString(input.resolveSibling("Other.java"), "package $pkg; class $type {}")
            val result = BackportIdentifierPass().apply(root)
            assertTrue(result.changes.isEmpty(), result.changes.toString())
            assertTrue(result.errors.isNotEmpty(), result.errors.toString())
            assertEquals(original, Files.readString(input))
        }
    }

    @Test fun `comments about MatchException are not references but a simple name is`() {
        put(original.replace("// extra", "// MatchException extra"))
        assertTrue(BackportIdentifierPass().apply(root).changes.single().after.contains(arm))
        untouched(original.replace("final class Decode {", "final class Decode { MatchException ex;"))
    }

    @Test fun `unrelated newer language syntax does not suppress a native switch`() {
        put(original)
        val sibling = input.resolveSibling("Other.java")
        val source = "/* package net.minecraft.nbt; */ // package ignored;\r\n" +
            "package thirdparty; class Other { java.util.function.Function<String,String> v = _ -> null; }"
        Files.writeString(sibling, source)
        val pass = BackportIdentifierPass()
        val report = pass.analyze(root)
        assertEquals(emptyList(), report.errors)
        // An unrelated Java 22 lambda is independently eligible. Both files
        // must retain their own exact edit and their original line endings.
        assertEquals(2, report.changes.size)
        val decode = original.replace("import net.minecraft.nbt.Tag;",
            "import java.lang.MatchException;\nimport net.minecraft.nbt.Tag;")
            .replace("        };", "            $arm\n        };")
        val other = source.replace("_ ->", "modporterUnused0 ->")
        assertEquals(mapOf(input to original, sibling to source), report.changes.associate { it.file to it.before })
        assertEquals(mapOf(input to decode, sibling to other), report.changes.associate { it.file to it.after })
        assertEquals(original, Files.readString(input))
        assertEquals(source, Files.readString(sibling))
        assertEquals(report.changes, pass.apply(root).changes)
        assertEquals(decode, Files.readString(input))
        assertEquals(other, Files.readString(sibling))
        val replay = pass.analyze(root)
        assertEquals(emptyList(), replay.errors)
        assertTrue(replay.changes.isEmpty(), replay.changes.toString())
    }

    @Test fun `comments and source paths cannot mask a project type`() {
        put(original)
        val sibling = input.parent.resolve("build/Other.java")
        Files.createDirectories(sibling.parent)
        for (declaration in listOf("/* package unrelated; */ package net.minecraft.nbt;",
            "// package unrelated;\rpackage net.minecraft.nbt;", "package net./* other */minecraft.nbt;")) {
            Files.writeString(sibling, declaration + "class Tag {}")
            val report = BackportIdentifierPass().apply(root)
            assertTrue(report.changes.isEmpty(), report.changes.toString())
            assertEquals(original, Files.readString(input))
        }
    }

    @Test fun `native tag and caller mixins need their own proof`() {
        put(original)
        for (name in listOf("Decode", "Tag", "NumericTag", "ListTag", "CompoundTag", "ByteArrayTag", "IntArrayTag")) {
            Files.writeString(input.resolveSibling("Hook.java"), "package other; @Mixin($name.class) class Hook {}")
            val result = BackportIdentifierPass().apply(root)
            assertTrue(result.changes.isEmpty() && result.errors.isNotEmpty(), result.toString())
            assertEquals(original, Files.readString(input))
        }
    }

    @Test fun `no dispatch rewrite for altered or exceptional arms`() {
        untouched(original.replace("case ByteTag v -> 1;", "case ByteTag v -> throw fail();"))
        untouched(original.replace("case ByteTag v", "case final ByteTag v"))
        untouched(original.replace("final class Decode", "class Decode"))
        untouched(original.replace("static int dispatch", "@SomeProcessor static int dispatch"))
    }

    @Test fun `a refused sibling preserves all sources`() {
        put(original)
        val other = input.resolveSibling("Conflict.java")
        val conflict = "package probe; import net.minecraft.resources.Identifier; class ResourceLocation { Identifier id; }"
        Files.writeString(other, conflict)
        val result = BackportIdentifierPass().apply(root)
        assertTrue(result.errors.isNotEmpty())
        assertTrue(result.changes.single().after.contains(arm))
        assertEquals(original, Files.readString(input))
        assertEquals(conflict, Files.readString(other))
    }
}

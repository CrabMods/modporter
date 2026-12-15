package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportTagKeysTest {
    @TempDir lateinit var root: Path
    private val input get() = root.resolve("src/main/java/sample/Bridge.java")
    private val original = """
        package sample;
        import java.util.Set;
        import net.minecraft.nbt.CompoundTag;

        final class Bridge {
            static Contents copy(CompoundTag node) {
                Set<String> names = node.keySet();
                Contents.Collector result = Contents.collector();
                for (String item : names) {
                    result.add(item, convert(node.get(item)));
                }
                return result.finish();
            }
        }
    """.trimIndent()

    private fun put(text: String) {
        Files.createDirectories(input.parent)
        Files.writeString(input, text)
    }

    private fun untouched(text: String) {
        assertTrue(text != original)
        put(text)
        val result = BackportIdentifierPass().apply(root)
        assertTrue(result.changes.isEmpty(), result.toString())
        assertEquals(text, Files.readString(input))
    }

    @Test fun `one key token is the entire projection`() {
        for (nl in listOf("\n", "\r\n")) {
            val before = original.replace("\n", nl)
            put(before)
            val plan = BackportIdentifierPass().analyze(root)
            assertTrue(plan.errors.isEmpty(), plan.errors.toString())
            assertEquals(before, Files.readString(input))
            val after = before.replace("node.keySet()", "node.getAllKeys()")
            assertEquals(after, plan.changes.single().after)
            assertTrue(plan.notes.any { it.section == "backport-native-compound-iteration" })
            val receipt = BackportIdentifierPass().apply(root)
            assertEquals(plan.changes, receipt.changes)
            assertEquals(after, Files.readString(input))
            assertTrue(BackportIdentifierPass().analyze(root).changes.isEmpty())
        }
    }

    @Test fun `collector factory local names tabs and comments are not triggers`() {
        val renamed = original.replace("node", "parent").replace("Contents", "Fields")
            .replace("result", "store").replace("item", "attribute").replace("names", "keys")
            .replace(".add(", ".append(").replace(".finish()", ".freeze()")
            .replace("convert", "lift").replace(".collector()", ".newBuilder()")
            .replace("parent.keySet()", "parent.\t/* keySet() 字 🟣 */keySet  ()")
            .replace("String attribute", "final String attribute")
        put(renamed)
        val result = BackportIdentifierPass().apply(root)
        assertEquals(renamed.replace("*/keySet  ()", "*/getAllKeys  ()"), result.changes.single().after)
    }

    @Test fun `refuses a modified reassigned reused captured or returned live view`() {
        for (extra in listOf("names.add(item);", "names.remove(item);", "throw failure(names);",
            "alias = names;", "names = node.keySet();", "node.remove(item);", "names.clear();",
            "work(() -> names.size());", "node = next();", "return escape(node);")) {
            untouched(original.replace("result.add(", "$extra result.add("))
            untouched(original.replace("Contents.Collector", "$extra Contents.Collector"))
        }
        for (expr in listOf("names.stream()", "result.finish(names)", "names", "wrap(result, names)"))
            untouched(original.replace("result.finish()", expr))
        untouched(original.replace("Contents.collector()", "Contents.collector(names)"))
        untouched(original.replace("Contents.collector()", "node.collector()"))
        untouched(original.replace("Contents.collector()", "names.collector()"))
        untouched(original.replace("String item : names", "String item : copy(names)"))
        untouched(original.replace("String item : names", "String item : node.keySet()"))
    }

    @Test fun `no cross key or indirect collection reads`() {
        for ((a, b) in listOf("item, convert" to "key, convert", "node.get(item)" to "other.get(item)",
            "node.get(item)" to "node.remove(item)", "node.get(item)" to "node.get(another)",
            "node.get(item)" to "node.get(item + suffix)", "node.get(item)" to "node.get(names)",
            "node.get(item)" to "node.get(item, names)", "convert(" to "names.convert(",
            "result.add(" to "getResult().add(", "node.keySet()" to "other.keySet()",
            "node.keySet()" to "getTag().keySet()", "node.keySet()" to "node.keySet(1)",
            "Set<String>" to "Set<Object>", "Set<String>" to "var", "String item" to "Object item",
            "return result.finish();" to "return result.finish(); extra();")) untouched(original.replace(a, b))
    }

    @Test fun `requires native imports concrete owner and a static typed reader`() {
        for ((a, b) in listOf("final class" to "class", "class Bridge" to "class Bridge<CompoundTag>",
            "class Bridge" to "class Bridge extends Hidden", "static Contents" to "Contents",
            "static Contents" to "static <CompoundTag> Contents", "static Contents" to "@Decorated static Contents",
            "CompoundTag node" to "MyCompoundTag node", "CompoundTag node" to "CompoundTag node, int extra",
            "net.minecraft.nbt.CompoundTag;" to "somewhere.CompoundTag;",
            "java.util.Set;" to "my.Set;", "java.util.Set;" to "java.util.*;",
            "package sample;" to "package sample; import static other.Factories.*;",
            "package sample;" to "package sample; import other.String;",
            "package sample;" to "package sample; import other.CompoundTag;",
            "package sample;" to "package sample; class CompoundTag {}",
            "final class Bridge {" to "final class Bridge { class Set {}")) untouched(original.replace(a, b))
    }

    @Test fun `refuse custom subclasses namespaces and direct hooks even in a sibling file`() {
        put(original)
        for (other in listOf("package sample; class String {}", "package java.util; interface Set {}",
            "package net.minecraft.nbt; class CompoundTag {}",
            "package sample; class Mine extends net.minecraft.nbt.CompoundTag {}",
            "package sample; class Holder { Object value = new CompoundTag() {}; }",
            "package sample; @Mixin(CompoundTag.class) class Hook {}",
            "package sample; @Mixin(Bridge.class) class Hook {}")) {
            Files.writeString(input.resolveSibling("Other.java"), other)
            val receipt = BackportIdentifierPass().apply(root)
            assertTrue(receipt.errors.isNotEmpty() && receipt.changes.isEmpty(), receipt.toString())
            assertEquals(original, Files.readString(input))
        }
    }

    @Test fun `collecting keys does not authorize list unwrapping`() {
        val mixed = original.replace("package sample;", "package sample; import net.minecraft.nbt.ListTag;")
            .replace("class Bridge {", "class Bridge { static void append() {" +
                " ListTag list = new ListTag(); list.addAndUnwrap(child()); }")
        put(mixed)
        val receipt = BackportIdentifierPass().apply(root)
        assertTrue(receipt.errors.any { "ordinary ListTag.add is not equivalent" in it })
        assertEquals(mixed.replace("node.keySet()", "node.getAllKeys()"), receipt.changes.single().after)
        assertEquals(mixed, Files.readString(input))
    }
}

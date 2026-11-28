package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612RemovedAnnotationsPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** The 1.21.1 nullness defaults removed in 26.1.2 are regenerated with the same declaration and every annotation use follows them. */
class Neo2612RemovedAnnotationsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content) }

    private fun project(): Path {
        val root = temp.resolve("lib").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        return root
    }

    @Test fun `package and type annotations follow the regenerated declarations`() {
        val root = project()
        val info = put(root, "src/main/java/example/package-info.java", """
            @javax.annotation.ParametersAreNonnullByDefault
            @net.minecraft.MethodsReturnNonnullByDefault
            @net.minecraft.FieldsAreNonnullByDefault
            package example;
        """.trimIndent())
        val imported = put(root, "src/main/java/example/sub/Thing.java", """
            package example.sub;
            import net.minecraft.MethodsReturnNonnullByDefault;
            @MethodsReturnNonnullByDefault
            public class Thing {}
        """.trimIndent())
        val wildcard = put(root, "src/main/java/example/other/Other.java", "package example.other;\nimport net.minecraft.*;\n@MethodsReturnNonnullByDefault\nclass Other {}\n")
        val result = Neo2612RemovedAnnotationsPass().apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.annotations"
        assertEquals("""
            @javax.annotation.ParametersAreNonnullByDefault
            @$pkg.MethodsReturnNonnullByDefault
            @$pkg.FieldsAreNonnullByDefault
            package example;
        """.trimIndent(), info.readText())
        assertEquals("package example.sub;\nimport $pkg.MethodsReturnNonnullByDefault;\n@MethodsReturnNonnullByDefault\npublic class Thing {}", imported.readText())
        assertEquals("package example.other;\nimport net.minecraft.*;\n@$pkg.MethodsReturnNonnullByDefault\nclass Other {}\n", wildcard.readText())
        val methods = root.resolve("src/main/java/${pkg.replace('.', '/')}/MethodsReturnNonnullByDefault.java").readText()
        assertTrue("@TypeQualifierDefault({ElementType.METHOD})" in methods && "@Retention(RetentionPolicy.RUNTIME)" in methods && "@Nonnull" in methods &&
            "public @interface MethodsReturnNonnullByDefault {\n}" in methods && methods.startsWith("// SPDX-License-Identifier: Apache-2.0"), methods)
        val fields = root.resolve("src/main/java/${pkg.replace('.', '/')}/FieldsAreNonnullByDefault.java").readText()
        assertTrue("@TypeQualifierDefault({ElementType.FIELD})" in fields, fields)
        assertEquals(2, result.notes.size)
        // A second run finds nothing left to change.
        assertTrue(Neo2612RemovedAnnotationsPass().apply(root).changes.isEmpty())
    }

    @Test fun `a same-named project annotation or other import is left alone`() {
        val root = project()
        put(root, "src/main/java/example/MethodsReturnNonnullByDefault.java", "package example;\npublic @interface MethodsReturnNonnullByDefault {}\n")
        val own = put(root, "src/main/java/example/A.java", "package example;\nimport net.minecraft.*;\n@MethodsReturnNonnullByDefault\nclass A {}\n")
        val other = put(root, "src/main/java/example/b/B.java", "package example.b;\nimport example.MethodsReturnNonnullByDefault;\nimport net.minecraft.*;\n@MethodsReturnNonnullByDefault\nclass B {}\n")
        val before = own.readText() to other.readText()
        val result = Neo2612RemovedAnnotationsPass().apply(root)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.errors.joinToString())
        assertEquals(before, own.readText() to other.readText())
        assertFalse(root.resolve("src/main/java/com").exists())
    }

    @Test fun `a removed annotation type used as a type fails closed`() {
        val root = project()
        val file = put(root, "src/main/java/example/C.java", "package example;\nclass C { Class<?> k = net.minecraft.MethodsReturnNonnullByDefault.class; }\n")
        val before = file.readText()
        val result = Neo2612RemovedAnnotationsPass().apply(root)
        assertTrue(result.errors.single().contains("is used as a type"), result.errors.joinToString())
        assertEquals(before, file.readText())
    }
}

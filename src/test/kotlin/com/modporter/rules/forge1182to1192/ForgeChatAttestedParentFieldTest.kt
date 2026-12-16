package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.ResourceLock

@ResourceLock("modporter.forge1182.sourceClasspathManifest")
class ForgeChatAttestedParentFieldTest {
    @TempDir lateinit var sandbox: Path

    private val before = """
        package demo;
        import dependencies.Parent;
        import net.minecraft.network.chat.*;
        public class Tooltip extends Parent {
            public Component plain() { return new TextComponent("example"); }
        }
    """.trimIndent() + "\n"

    private fun test(parent: String, accept: Boolean, shadow: Boolean = !accept, input: String = before) {
        val dependency = Files.createDirectories(sandbox.resolve("dependency")).resolve("Parent.java")
        Files.writeString(dependency, parent)
        val classes = Files.createDirectories(sandbox.resolve("classes"))
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "-proc:none", "-d", classes.toString(), dependency.toString()))
        val jar = sandbox.resolve("attested.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            Files.walk(classes).use { tree -> tree.filter(Files::isRegularFile).sorted().forEach { file ->
                out.putNextEntry(JarEntry(classes.relativize(file).toString().replace('\\', '/')))
                Files.copy(file, out)
                out.closeEntry()
            } }
        }
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)))
        val manifest = Files.writeString(sandbox.resolve("source-classpath.tsv"), "$digest\t$jar\n")
        val property = SourceClassAncestry.MANIFEST_PROPERTY
        val old = System.getProperty(property)
        try {
            System.setProperty(property, manifest.toString())
            val root = sandbox.resolve("project")
            val source = root.resolve("src/main/java/demo/Tooltip.java")
            Files.createDirectories(source.parent)
            Files.writeString(source, input)
            val pass = LegacyChatFactories()
            val a = pass.analyze(root)
            assertEquals(input, Files.readString(source))
            assertEquals(a, pass.apply(root))
            val expectedSkips = if (shadow) listOf("src/main/java/demo/Tooltip.java: inherited Component value shadows the target chat factory; source retained") else emptyList()
            assertEquals(expectedSkips, a.skipped)
            assertTrue(a.errors.isEmpty())
            assertEquals(if (accept) 1 else 0, a.changes.size)
            assertEquals(if (accept) input.replace("new TextComponent(", "Component.literal(") else input,
                Files.readString(source))
        } finally {
            if (old == null) System.clearProperty(property) else System.setProperty(property, old)
        }
    }

    @Test fun attestedParentWithoutShadowsStillMigrates() =
        test("package dependencies; public class Parent {}", true)
    @Test fun inheritedParentValueDoesNotCaptureTheTargetQualifier() =
        test("package dependencies; public class Parent { public static final String Component = \"inherited\"; }", false)
    @Test fun inheritedInterfaceValueDoesNotCaptureTheTargetQualifier() =
        test("package dependencies; interface ParentFields { String Component = \"inherited\"; } public class Parent implements ParentFields {}", false)
    @Test fun valueWithLegacyTypeNameDoesNotShadowTypePosition() =
        test("package dependencies; public class Parent { public static final String TextComponent = \"type-name-control\"; }", true)

    @Test fun commentTextWithoutANativeConstructorDoesNotReportAFalseBlocker() =
        test("package dependencies; public class Parent { public static final String Component = \"inherited\"; }",
            false, shadow = false, input = before.replace("new TextComponent(\"example\")", "null /* TextComponent */"))

    @Test fun unknownUnrelatedAncestorDoesNotClaimAnInheritedShadow() =
        test("package dependencies; public class Parent { public static final String Component = \"inherited\"; }",
            false, shadow = false, input = before.replace("dependencies.Parent;", "dependencies.Other;").replace("extends Parent", "extends Other"))

}

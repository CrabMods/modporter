package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeLiteralResourcePathCasePassTest {
    @TempDir lateinit var root: Path

    private fun checkSource(source: String, count: Int) {
        val file = root.resolve("Fixture.java")
        Files.writeString(file, source)
        val pass = ForgeLiteralResourcePathCasePass()
        for (result in listOf(pass.analyze(root), pass.apply(root))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.errors.isEmpty())
            assertEquals(count, result.refusals.size)
            assertEquals(source, Files.readString(file))
        }
    }

    @Test fun nativeLiteralConstructorShapesReportOnceEach() {
        checkSource("""
            import net.minecraft.util.ResourceLocation;
            class Fixture {
                Object a() { return new ResourceLocation(("example:textures/Case.png")); }
                Object b() { return new net.minecraft.util.ResourceLocation("example", "textures/Item.png"); }
                Object c() { return new ResourceLocation("BarePath"); }
            }
        """.trimIndent(), 3)
    }

    @Test fun ignoresDynamicCanonicalAnonymousAndUnrelated() {
        checkSource("""
            class ResourceLocation { ResourceLocation(String value) {} }
            class Fixture {
                Object a() { return new ResourceLocation("example:textures/Case.png"); }
                Object b() { return new net.minecraft.util.ResourceLocation("UPPER", "textures/item.png"); }
                Object c(String path) { return new net.minecraft.util.ResourceLocation(path); }
                Object d() { return new net.minecraft.util.ResourceLocation("example:A") {}; }
                Object e() { return new net.minecraft.util.ResourceLocation("example:textures/item.png"); }
            }
        """.trimIndent(), 0)
    }

    @Test fun sourceAuthorityShadowIsNotReported() {
        Files.writeString(root.resolve("ResourceLocation.java"),
            "package net.minecraft.util; public class ResourceLocation { public ResourceLocation(String s) {} }")
        checkSource("""
            import net.minecraft.util.ResourceLocation;
            class Fixture { Object a() { return new ResourceLocation("Uppercase"); } }
        """.trimIndent(), 0)
    }
}

package com.modporter.cli

import com.github.ajalt.clikt.core.UsageError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransactionalPortTest {
    @TempDir lateinit var temp: Path

    @Test fun cliPreviewAndLateVetoNeverPrepopulateTheOutput() {
        fun entry(id: String): String {
            val path = temp.resolve("$id.jar")
            JarOutputStream(Files.newOutputStream(path)).use {
                it.putNextEntry(JarEntry(id))
                it.write(id.toByteArray())
                it.closeEntry()
            }
            val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
            return """{"path":"$id.jar","sha256":"$hash"}"""
        }
        val lock = temp.resolve("sdk.json")
        lock.writeText("""{"schema":"modporter.sdk-pair.v1","route":"forge-1.19.2-to-forge-1.18.2",
            "source":${entry("old")},"target":${entry("new")},"sourceClasspath":[],"targetClasspath":[]}""")
        val root = temp.resolve("input").createDirectories()
        val java = root.resolve("src/main/java").createDirectories()
        root.resolve("gradle/wrapper").createDirectories().resolve("gradle-wrapper.jar").writeText("fixture")
        java.resolve("A.java").writeText("""class A { Object a = net.minecraft.network.chat.Component.literal("x"); }""")
        val last = java.resolve("Z.java")
        last.writeText("""import net.minecraft.client.resources.model.BakedModel;
            class Z { Object render(BakedModel model) { return model.getRenderTypes(null,null,null); } }""")
        val sentinel = temp.resolve("shared.cfg")
        val at = "public net.minecraft.data.CachedOutput"
        sentinel.writeText(at)
        val build = root.resolve("build.gradle")
        val coordinate = "dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }\n"
        val report = temp.resolve("report.md")
        val out = temp.resolve("output")
        val args = listOf("--src", root.toString(), "--out", out.toString(), "--experimental", "--offline",
            "--from", "forge@1.19.2", "--to", "forge@1.18.2", "--sdk-lock", lock.toString(), "--report", report.toString())
        build.writeText(coordinate + "minecraft { accessTransformer = file('" +
            sentinel.toString().replace('\\', '/') + "') }")
        assertFailsWith<UsageError> { PortCommand().parse(args + "--dry-run") }
        assertTrue("0 applied" in report.readText())
        assertEquals(at, sentinel.readText())
        assertFalse(Files.exists(out))
        build.writeText(coordinate)
        assertFailsWith<UsageError> { PortCommand().parse(args) }
        assertTrue("getRenderTypes" in report.readText() && "0 applied" in report.readText())
        assertFalse(Files.exists(out))
        assertEquals(coordinate, build.readText())
        last.writeText("class Z {}")
        PortCommand().parse(args)
        assertTrue("new TextComponent" in out.resolve("src/main/java/A.java").readText())
        assertEquals(coordinate, build.readText())
    }
}

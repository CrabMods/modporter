package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165CapabilitySideTest {
    @TempDir lateinit var root: Path

    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.capabilitySide.source")
        val target = System.getProperty("modporter.capabilitySide.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker, "${Forge1165CapabilitySidePass.profile}\n$inputs\n")
        return f to Forge1165CapabilitySidePass(marker).apply(project)
    }


    private fun source(body: String, extra: String = "") = """
        package proof;
        import net.minecraft.util.Direction;
        import net.minecraftforge.common.capabilities.Capability;
        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.common.util.LazyOptional;
        public class Probe implements ICapabilityProvider {
            @Override public <V> LazyOptional<V> getCapability(Capability<V> cap, Direction face) {
                $body
            }
            $extra
        }
    """.trimIndent()

    @Test fun actualInterfaceOverrideRebinds() {
        val (f, r) = run("keep", source("return LazyOptional.empty();"))
        assertEquals(1, r.changes.size)
        assertTrue(r.skipped.isEmpty())
        assertTrue(r.errors.isEmpty())
        assertTrue(Files.readString(f).contains("net.minecraft.core.Direction face"))
        assertTrue(Files.readString(f).contains("return LazyOptional.empty();"))
    }

    @Test fun observingSideIsNotAnUnusedParameter() {
        val before = source("if (face == null) return LazyOptional.empty(); return LazyOptional.of(() -> null);")
        val (f, r) = run("observed", before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before, Files.readString(f))
    }

    @Test fun capabilityCallerRemainsInItsOwnScope() {
        val before = source("return LazyOptional.empty();",
            "public <V> LazyOptional<V> caller(Capability<V> cap) { return getCapability(cap, null); }")
        val (f, r) = run("caller", before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before, Files.readString(f))
    }

    @Test fun inverseRolesCannotWrite() {
        val before = source("return LazyOptional.empty();")
        val (f, r) = run("inverse", before, reverse = true)
        assertTrue(r.errors.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before, Files.readString(f))
    }
}

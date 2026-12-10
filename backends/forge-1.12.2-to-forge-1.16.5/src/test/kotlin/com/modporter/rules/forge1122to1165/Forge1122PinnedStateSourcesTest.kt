package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122PinnedStateSourcesTest {
    @TempDir lateinit var temp: Path

    @Test fun authenticNativeListedAndUnlistedOverloadsStayDistinct() {
        val setting = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!setting.isNullOrBlank())
        val solver = CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(setting)), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.block.properties.IProperty;
            import net.minecraftforge.common.property.IExtendedBlockState;
            import net.minecraftforge.common.property.IUnlistedProperty;
            class Example {
                IBlockState listed(IBlockState state, IProperty<Boolean> key) { return state.withProperty(key, Boolean.TRUE); }
                IExtendedBlockState unlisted(IExtendedBlockState state, IUnlistedProperty<Boolean> key) { return state.withProperty(key, Boolean.TRUE); }
            }
        """.trimIndent()).result.orElseThrow()
        val result = BlockStatePropertyCalls.inspect(unit)
        assertEquals(1, result.edits.size)
        assertEquals(1, result.unlisted.size)
        assertTrue(result.unresolved.isEmpty())
        BlockStatePropertyCalls.apply(result)
        assertEquals("with", result.edits.single().call.nameAsString)
        assertEquals("withProperty", result.unlisted.single().nameAsString)
    }

    @Test fun sourceRootsAreReadOnlyDigestPinnedAndRejectNativeShadow() {
        val root = Files.createDirectories(temp.resolve("source"))
        val java = root.resolve("Authored.java")
        Files.writeString(java, "class Authored {}\n")
        val manifest = temp.resolve("manifest")
        val expected = PinnedSourceRoots.treeSha(root)
        Files.writeString(manifest, "$expected\t$root\n")
        assertEquals(root, PinnedSourceRoots.read(manifest.toString()).single().root)
        Files.writeString(java, "class Changed {}\n")
        assertFailsWith<IllegalArgumentException> { PinnedSourceRoots.read(manifest.toString()) }
        val nested = Files.createDirectories(root.resolve("net/minecraft"))
        Files.writeString(nested.resolve("Shadow.java"), "package net.minecraft; class Shadow {}")
        assertFailsWith<IllegalArgumentException> { PinnedSourceRoots.treeSha(root) }
    }
}

package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeWorldGeneratorSignaturePassTest {
    @TempDir lateinit var temp: Path
    private val pass = ForgeWorldGeneratorSignaturePass()

    @Test
    fun `analyze is nonmutating then apply changes just the fifth type preserving CRLF and is idempotent`() {
        val source = generator("sample.ice.caverns", "CavernGenerator",
            body = "// unused first, preserve this comment and a reference to the sixth param\n" +
                "String text = \"IChunkProvider first\";\n" +
                "if (provider != null) { world.toString(); }")
            .replace("\n", "\r\n")
        val file = put(temp, "Ice.java", source)
        val proposed = pass.analyze(temp)
        assertEquals(source, Files.readString(file))
        assertEquals(1, proposed.changeCount)
        assertTrue(proposed.errors.isEmpty(), proposed.errors.toString())

        assertEquals(proposed.changes, pass.apply(temp).changes)
        val expected = source.replace("IChunkProvider first,", "net.minecraft.world.gen.IChunkGenerator first,")
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.apply(temp).changeCount)
        assertEquals(expected, Files.readString(file))
    }

    @Test
    fun `independent package and fully qualified source signature`() {
        val source = generator("unrelated.terrain.replay", "Terrain",
            declaration = "net.minecraftforge.fml.common.IWorldGenerator",
            fifth = "net.minecraft.world.chunk.IChunkProvider",
            annotation = "@java.lang.Override", generatorImport = "")
        val file = put(temp, "Terrain.java", source)
        assertEquals(1, pass.apply(temp).changeCount)
        assertEquals(source.replace("net.minecraft.world.chunk.IChunkProvider first,",
            "net.minecraft.world.gen.IChunkGenerator first,"), Files.readString(file))
    }

    @Test
    fun `preserve unresolved owners differently scoped names referenced providers or other shapes`() {
        val cases = listOf(
            generator("outside.tenant", "WrongOwner", generatorImport = "import vendor.IWorldGenerator;"),
            generator("outside.tenant", "WildcardOwner", generatorImport = "import net.minecraftforge.fml.common.*;"),
            generator("outside.tenant", "UsedProvider", body = "if (first != null) first.toString();"),
            generator("outside.tenant", "CapturedProvider",
                body = "Runnable closure = () -> first.toString(); closure.run();"),
            generator("outside.tenant", "WrongOverride", annotation = "@custom.Override"),
            generator("outside.tenant", "WrongDescriptor", sixth = "Object"),
            generator("outside.tenant", "TypeAnnotation", fifth = "@custom.TypeMark IChunkProvider"),
            generator("outside.tenant", "GenericProvider", fifth = "IChunkProvider<String>"),
            generator("outside.tenant", "AlreadyTarget", fifth = "net.minecraft.world.gen.IChunkGenerator"),
            generator("outside.tenant", "AlternativeOverload", extra = "public void generate() {}")
        )
        cases.forEachIndexed { n, source ->
            val folder = temp.resolve("case$n")
            val file = put(folder, "Candidate.java", source)
            assertEquals(0, pass.apply(folder).changeCount, source)
            assertEquals(source, Files.readString(file))
        }
    }

    @Test
    fun `unattributed direct calls and method references prevent unsafe contract edits`() {
        val folder = temp.resolve("caller")
        val source = generator("different.project", "Generator")
        val generator = put(folder, "Generator.java", source)
        val other = put(folder, "Other.java", "package different.project; class Other {" +
            " void call(Generator x) { x.generate(null,0,0,null,null,null); }}")
        assertEquals(0, pass.apply(folder).changeCount)
        assertEquals(source, Files.readString(generator))

        Files.writeString(other, "package different.project; class Other {" +
            " void call(Generator x) { Object r = x::generate; }}")
        assertEquals(0, pass.apply(folder).changeCount)
        assertEquals(source, Files.readString(generator))
    }

    private fun put(root: Path, name: String, source: String): Path {
        Files.createDirectories(root)
        return Files.writeString(root.resolve(name), source)
    }

    private fun generator(
        pkg: String,
        klass: String,
        declaration: String = "IWorldGenerator",
        fifth: String = "IChunkProvider",
        sixth: String = "IChunkProvider",
        annotation: String = "@Override",
        generatorImport: String = "import net.minecraftforge.fml.common.IWorldGenerator;",
        body: String = "world.toString();",
        extra: String = ""
    ): String = """
        package $pkg;
        import java.util.Random;
        import net.minecraft.world.World;
        import net.minecraft.world.chunk.IChunkProvider;
        $generatorImport
        class $klass implements $declaration {
            $annotation
            public void generate(Random random, int x, int z, World world,
                                 $fifth first, $sixth provider) {
                $body
            }
            $extra
        }
    """.trimIndent()
}

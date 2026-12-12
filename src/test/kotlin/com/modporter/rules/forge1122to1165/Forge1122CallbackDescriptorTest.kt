package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122CallbackDescriptorTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/local/Surface.java")
    private val lang get() = root.resolve("src/main/resources/assets/local/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val body = """
        package local;
        import javax.annotation.Nonnull;
        import net.minecraft.entity.player.EntityPlayer;
        import net.minecraft.block.state.IBlockState;
        import net.minecraft.item.EnumDyeColor;
        import net.minecraft.item.ItemStack;
        public interface Surface {
            // The old EntityPlayer and IBlockState are opaque here.
            enum Result { FIRST, SECOND }
            Result mark(@Nonnull ItemStack held, final EntityPlayer user, int mode);
            EnumDyeColor shade(IBlockState surface);
        }
    """.trimIndent()
    private fun put(path: Path, source: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, source)
    }
    private fun declarations() = Forge1122StableProducerPass(Forge1122StableProducerPass.DESCRIPTORS_MODE)
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        declarations(), Forge1122ProjectLanguagesPass("closed")))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StableProducerPass.API_ANNOTATIONS,
            Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "Verified native types and parameter annotation required")
        put(file, body)
        put(lang, "local.surface=Layer\n")
    }

    @Test fun onlyTypeSlotsChangeAlongsideAnIndependentResource() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(7, preview.changes.size)
        assertEquals(body, Files.readString(file))
        assertFalse(Files.exists(json))
        val applied = pass().apply(root)
        assertEquals(6, applied.changes.count { it.file == file })
        val expected = body.lines().joinToString("\n") {
            if (it.trimStart().startsWith("//")) it else it.replace("EntityPlayer", "PlayerEntity")
                .replace("block.state.IBlockState", "block.BlockState")
                .replace("IBlockState", "BlockState").replace("EnumDyeColor", "DyeColor")
        }
        assertEquals(expected, Files.readString(file))
        assertTrue(Files.exists(json))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty(), again.refusals.toString())
    }

    @Test fun rebindsDistinctTypesWithoutClaimingAnyExecutableCode() {
        val other = """
            package local;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public interface Surface {
                boolean place(World context, BlockPos point, EnumFacing face, EntityPlayerMP sender, long stamp);
            }
        """.trimIndent()
        put(file, other)
        val descriptor = declarations()
        val independent = Forge1122EntityPositionPass(targetAbi = null).analyze(root)
        assertTrue(independent.skipped.isNotEmpty())
        val reserved = Forge1122EntityPositionPass(targetAbi = null, stableProducers = descriptor).analyze(root)
        assertTrue(reserved.skipped.isEmpty() && reserved.errors.isEmpty())
        val applied = descriptor.apply(root, listOf(reserved))
        assertEquals(4, applied.changes.size, applied.refusals.toString())
        assertEquals(other.replace("EntityPlayerMP", "ServerPlayerEntity").replace("EnumFacing", "Direction"),
            Files.readString(file))
    }

    private fun held() {
        val before = Files.readString(file)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), before)
        assertEquals(before, Files.readString(file))
        assertFalse(Files.exists(json))
        assertTrue(Files.exists(lang))
    }
    @Test fun noBodiesFlagsFieldsOverloadsOrUnverifiedAnnotations() {
        for (source in listOf(
            body.replace("Result mark(", "default Result mark(").replace("mode);", "mode) { return Result.FIRST; }"),
            body.replace("int mode", "int... mode"),
            body.replace("ItemStack held", "ItemStack[] held"),
            body.replace("int mode", "@Nonnull int mode"),
            body.replace("@Nonnull", "@Nonnull() @Deprecated"),
            body.replace("Result mark", "int extra = 4; Result mark"),
            body.replace("FIRST, SECOND", "FIRST, SECOND; int extra"),
            body.replace("shade(", "mark("),
            body.replace("Surface {", "Surface extends java.io.Serializable {"),
            body.replace("int mode);", "int mode) throws Exception;"),
            body.replace("EnumDyeColor shade", "<T> EnumDyeColor shade"),
            body.replace("interface Surface", "interface Surface<T>"),
        )) {
            put(file, source)
            held()
        }
    }
    @Test fun rejectImplicitConsumersAndLocallyDeclaredBinaryOwners() {
        val peer = file.resolveSibling("Peer.java")
        for (extra in listOf("abstract class Peer implements Surface {}",
            "class Peer { Object read(Surface s) { return s.shade(null); } }",
            "class Peer { Surface.Result value; }")) {
            put(peer, "package local; " + extra)
            held()
        }
        Files.delete(peer)
        put(root.resolve("src/main/java/javax/annotation/Nonnull.java"),
            "package javax.annotation; public @interface Nonnull {}")
        held()
    }
    @Test fun installationFailureRestoresTheApiAndItsCompanionResource() {
        var observed = false
        val finalCheck = object : Forge1122ProjectResourcesPass() {
            override val name = "Test the post-install barrier"
            override val order = 999
            override val scopes = listOf(Scope("test.final-check") { _ ->
                Plan(emptyList(), null, { installed, _ ->
                    if (installed) {
                        observed = "PlayerEntity" in Files.readString(file) && Files.exists(json)
                        error("late refusal")
                    }
                }, { next -> next() })
            })
        }
        val migration = Forge1122ProjectResourcesPass.combine(listOf(declarations(),
            Forge1122ProjectLanguagesPass("closed"), finalCheck))
        val result = migration.apply(root)
        assertTrue(observed, result.toString())
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty())
        assertEquals(body, Files.readString(file))
        assertEquals("local.surface=Layer\n", Files.readString(lang))
        assertFalse(Files.exists(json))
    }
}

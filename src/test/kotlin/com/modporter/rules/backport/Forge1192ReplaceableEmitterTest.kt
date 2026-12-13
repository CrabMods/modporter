package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ReplaceableEmitterTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192ReplaceableEmitter
    private val base get() = root.resolve("src/main/java")
    private val lamp get() = base.resolve("led/Flare.java")
    private val catalog get() = base.resolve("catalog/Lights.java")
    private val plain get() = base.resolve("factory/Factory.java")
    private val direct = """
        package factory;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.state.BlockBehaviour;
        public class Factory {
            public static Block emitter() {
                return new Block(BlockBehaviour.Properties.of().noCollission().noOcclusion().replaceable().noLootTable().lightLevel(s -> 11));
            }
        }
    """.trimIndent() + "\n"
    private val registry = """
        package catalog;
        import led.Flare;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.state.BlockBehaviour;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        public final class Lights {
            private static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "lights");
            public static final RegistryObject<Flare> FLARE = BLOCKS.register(
                    "flare", () -> new Flare(BlockBehaviour.Properties.of()
                            .noCollission()
                            .noOcclusion()
                            .replaceable()
                            .noLootTable()
                            .lightLevel(state -> 15) // preserve endpoint and comment
                    ));
        }
    """.trimIndent() + "\n"
    private val implementation = """
        package led;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.level.block.BaseEntityBlock;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.level.BlockGetter;
        import net.minecraft.world.phys.shapes.CollisionContext;
        import net.minecraft.world.phys.shapes.Shapes;
        import net.minecraft.world.phys.shapes.VoxelShape;

        public final class Flare extends BaseEntityBlock {
            public Flare(Properties p) { super(p); }
            @Override public VoxelShape getCollisionShape(BlockState s, BlockGetter r, BlockPos p, CollisionContext c) {
                return Shapes.empty();
            }
            @Override public VoxelShape getShape(BlockState s, BlockGetter r, BlockPos p, CollisionContext c) {
                return Shapes.empty();
            }
            @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return null; }
        }
    """.trimIndent() + "\n"

    private val target = "new net.minecraft.world.level.material.Material(net.minecraft.world.level.material.MaterialColor.NONE, false, false, false, false, false, true, net.minecraft.world.level.material.PushReaction.NORMAL)"

    private fun setup(a: String = direct, b: String = registry, c: String = implementation) {
        for ((file, text) in mapOf(plain to a, catalog to b, lamp to c)) {
            file.parent.createDirectories()
            file.writeText(text)
        }
    }

    private fun hold() {
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = pass.analyze(root)
        assertTrue(dry.changes.isEmpty() && dry.refusals.size == 1, dry.toString())
        assertEquals(dry, pass.apply(root))
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun pairedPublicFactoryAndIndependentRegistration() {
        setup()
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = pass.analyze(root)
        assertEquals(2, dry.changes.size, dry.toString())
        assertTrue(dry.refusals.isEmpty())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        assertEquals(dry, pass.apply(root))
        assertEquals(implementation, lamp.readText())
        assertEquals(direct.replace("Properties.of()", "Properties.of($target)")
            .replace(".replaceable()", ""), plain.readText())
        assertEquals(registry.replace("Properties.of()", "Properties.of($target)")
            .replace("\n                    .replaceable()", ""), catalog.readText())
        assertTrue(pass.apply(root).let { it.refusals.isEmpty() && it.changes.isEmpty() })
    }

    @Test fun sourceSpansPreserveTabsCommentsAndEitherBrightnessEndpoint() {
        val text = registry.replace("    ", "\t").replace("\n", "\r\n")
        val input = direct.replace("s -> 11", "(level) -> 0")
        setup(a = input, b = text)
        assertEquals(2, pass.apply(root).changes.size)
        assertEquals(input.replace("Properties.of()", "Properties.of($target)").replace(".replaceable()", ""),
            plain.readText())
        val out = catalog.readText()
        assertTrue("// preserve endpoint and comment" in out)
        assertTrue("\t.noCollission()" in out && "\r\n" in out && '\n' !in out.replace("\r\n", ""))
        assertTrue("state -> 15" in out && "Material.AIR" !in out && ".air()" !in out)
    }

    @Test fun materialOrEscapedOwnerCanNeverBeGuessed() {
        for ((from, to) in listOf(
            "import net.minecraft.world.level.block.state." to "import mimic.",
            "import net.minecraft.world.level.block.Block;" to "import mimic.Block;",
            "public class Factory" to "public class Factory extends Foreign",
            "public class Factory {" to "public class Factory { int net;",
            "public class Factory {" to "public class Factory { int BlockBehaviour;",
            "public static Block" to "public static <Block> Block",
            "public static Block" to "public static Object",
            "return new Block(" to "return other(new Block(",
            "s -> 11" to "s -> f()",
            "s -> 11" to "s -> 16",
            "s -> 11" to "s -> -1",
            "s -> 11" to "s -> s.emission()",
            "s -> 11" to "other::emission",
            ".noCollission()" to ".noCollission().air()",
            ".noCollission()" to ".forceSolidOff()",
            ".noOcclusion()" to ".noOcclusion().ignitedByLava()",
            ".noOcclusion()" to ".noOcclusion() /* keep */",
            ".noOcclusion()" to "",
            ".replaceable()" to ".replaceable().replaceable()",
            ".noLootTable()" to ".noLootTable().air()",
            ".noLootTable()" to "",
            ".lightLevel(s -> 11)" to ".lightLevel(s -> 11).pushReaction(x)"
        )) {
            var bad = direct.replace(from, to)
            if (to.startsWith("return other")) bad = bad.replace("11));", "11)));")
            assertTrue(bad != direct)
            setup(a = bad)
            hold()
        }
    }

    @Test fun subclassMustBeClosedAndRemainAnEmptyNativeShape() {
        for ((from, to) in listOf(
            "import net.minecraft.world.level.block.BaseEntityBlock;" to "import mimic.BaseEntityBlock;",
            "import net.minecraft.world.phys.shapes.Shapes;" to "import other.Shapes;",
            "extends BaseEntityBlock" to "extends OtherBlock",
            "public Flare(Properties p)" to "public Flare(Other p)",
            "super(p);" to "super(p.air());",
            "super(p);" to "super(p); leak(p);",
            "super(p);" to "super(p); } public Flare(int n) { throw new Error();",
            "Shapes.empty()" to "Shapes.block()",
            "getShape(" to "getForeignShape(",
            "CollisionContext c" to "OtherContext c",
            "public final class Flare" to "@Mixin(Other.class) public final class Flare",
            "public final class Flare extends" to "public class Flare<T> extends",
            "extends BaseEntityBlock {" to "extends BaseEntityBlock { public boolean isAir() { return true; }",
            "extends BaseEntityBlock {" to "extends BaseEntityBlock { public Object Shapes;"
        )) {
            val bad = implementation.replace(from, to)
            assertTrue(bad != implementation)
            setup(c = bad)
            hold()
        }
        setup()
        lamp.deleteIfExists()
        hold()
    }

    @Test fun mismatchedRegistryAndAnnotatedConstructionAreAtomic() {
        for ((from, to) in listOf(
            "ForgeRegistries.BLOCKS" to "ForgeRegistries.ITEMS",
            "DeferredRegister<Block>" to "DeferredRegister<Other>",
            "RegistryObject<Flare>" to "RegistryObject<Block>",
            "import led.Flare;" to "import mirror.Flare;",
            "import net.minecraftforge.registries.DeferredRegister;" to "import mirror.DeferredRegister;",
            "BLOCKS.register" to "other.BLOCKS.register",
            "() -> new Flare" to "input -> new Flare",
            "public static final RegistryObject" to "@Marker public static final RegistryObject",
            "private static final DeferredRegister" to "private static DeferredRegister",
            "noCollission()" to "noCollission().forceSolidOn()"
        )) {
            val bad = registry.replace(from, to)
            assertTrue(bad != registry)
            setup(b = bad)
            hold()
        }
    }

    @Test fun peerMixinsAndAlternativeOwnersRefuseWithoutChangingAnySpans() {
        setup()
        val file = base.resolve("foreign/Peer.java")
        file.parent.createDirectories()
        for (body in listOf(
            "class Material {}", "class MaterialColor {}", "class PushReaction {}",
            "class Flare {}", "class Properties {}", "@Mixin(Flare.class) class Peer {}",
            "@Mixin(Block.class) class Peer {}", "@Mixin(targets=\"unknown\") class Peer {}"
        )) {
            file.writeText("package foreign; $body\n")
            hold()
        }
        file.writeText("package foreign; @Mixin(Other.class) class Peer {}\n")
        assertEquals(2, pass.apply(root).changes.size)
    }

    @Test fun independentWorldQueriesAndOrdinaryBuildersAreOutOfScope() {
        val outside = direct.replace(".replaceable()", "").replace("return new Block(",
            "// BlockBehaviour.Properties.of().replaceable()\n        return new Block(")
        setup(a = outside, b = registry.replace(".replaceable()", ""))
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        assertTrue(pass.apply(root).let { it.refusals.isEmpty() && it.changes.isEmpty() })
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }
}

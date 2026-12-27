package com.modporter.rules.forge189to1710

import org.junit.jupiter.api.Test
import kotlin.test.*

internal fun java189(body: String) = """
    import net.minecraft.world.World;
    import net.minecraft.util.BlockPos;
    import net.minecraft.util.EnumFacing;
    import net.minecraft.block.state.IBlockState;
    import net.minecraft.init.Blocks;
    class Sample {
        void visit(World world, int x, int y, int z) {
            $body
        }
    }
""".trimIndent()

class JavaBackportTest {
    private fun lower(body: String) = JavaBackport.rewrite(java189(body)).text
    private fun refuse(vararg bodies: String) {
        for (body in bodies) assertFails(body) { lower(body) }
    }

    @Test fun positionsCaptureValuesOnceAndRespectParameterScope() {
        val output = lower("""
            BlockPos p = new BlockPos(x, y, z);
            x++;
            world.isAirBlock(p);
            world.getTileEntity(new BlockPos(x, -2, 3));
            world.getBlockState(p).getBlock();
            world.markBlockForUpdate(p);
            world.setBlockToAir(p);
        """.trimIndent())
        assertContains(output, "final int pX = x, pY = y, pZ = z;")
        assertContains(output, "world.getTileEntity(x, -2, 3)")
        for (method in listOf("getBlock", "markBlockForUpdate", "isAirBlock", "setBlockToAir"))
            assertContains(output, "world.$method(pX, pY, pZ)")
        assertFalse("BlockPos" in output)
        val fq = "class C { boolean f(net.minecraft.world.World w) { " +
            "return w.isAirBlock(new net.minecraft.util.BlockPos(1, 2, 3)); } }"
        assertContains(JavaBackport.rewrite(fq).text, "return w.isAirBlock(1, 2, 3);")
    }

    @Test fun noCoordinateGuessesOrSideEffects() {
        refuse("world.isAirBlock(new BlockPos(x++, y, z));",
            "world.isAirBlock(new BlockPos(x, 2.5, z));",
            "world.isAirBlock(new BlockPos(foo(), y, z));",
            "world.isAirBlock(new BlockPos(x, y));",
            "other.isAirBlock(new BlockPos(x, y, z));",
            "world.isAirBlock(new BlockPos(x, /* important */ y, z));",
            "world.getBlockState(new BlockPos(x,y,z)).getValue(property);",
            "world.getBlockState(position());",
            "World copy = world; copy.getBlockState(position());",
            "BlockPos p = new BlockPos(x,y,z); consume(p);",
            "BlockPos p = new BlockPos(x,y,z); int pX = 0; world.isAirBlock(p);")
    }

    @Test fun unrelatedNamesAndLexicalTriviaSurvive() {
        val unrelated = """
            import unrelated.BlockPos;
            import other.EnumFacing;
            class Local {
                void run(BlockPos p) { dummy.getBlockState(p); EnumFacing.values(); }
            }
        """.trimIndent()
        assertEquals(unrelated, JavaBackport.rewrite(unrelated).text)
        val output = lower("// EnumFacing.values()\nString s = \"new BlockPos(1,2,3)\";\n\t" +
            "world.isAirBlock(new BlockPos(x,y,z));")
        assertContains(output, "// EnumFacing.values()")
        assertContains(output, "\"new BlockPos(1,2,3)\"")
        assertContains(output, "\tworld.isAirBlock(x, y, z)")
    }

    @Test fun noLeakedReceiverProofAcrossScopes() {
        val call = "world.isAirBlock(new BlockPos(x,y,z));"
        val good = java189(call)
        for (bad in listOf(good.replace("World world", "Object world"),
            good.replace("int x", "double x"),
            good.replace("class Sample", "class Sample<World>"),
            good.replace("class Sample", "class Sample extends Parent"),
            good.replace("import net.minecraft.util.BlockPos;", "import net.minecraft.util.*;"),
            "import net.minecraft.util.BlockPos.MutableBlockPos; class C { MutableBlockPos p; }",
            "import net.minecraft.block.properties.PropertyBool; class C { PropertyBool value; }",
            good.replace("class Sample", "import other.World; class Sample"),
            good + "\nclass Second { void visit(Object world, int x, int y, int z) { $call } }"))
            assertFails(bad) { JavaBackport.rewrite(bad) }
        refuse("Runnable r = () -> { $call };",
            "Object o = new Object() { World world; void visit() { $call } };",
            "class Nested { void visit() { $call } }",
            "Object EnumFacing = fake; int x1 = EnumFacing.UP.getFrontOffsetY();",
            "int net = 0; $call")
    }

    @Test fun directionsAreLimitedToSharedConstantsAndOffsetReads() {
        for (face in listOf("UP", "DOWN", "NORTH", "SOUTH", "EAST", "WEST")) {
            val output = lower("EnumFacing side = EnumFacing.$face; int a = side.getFrontOffsetX(); " +
                "int b = EnumFacing.$face.getFrontOffsetZ(); int c = side.getFrontOffsetY();")
            assertContains(output, "final $DIRECTION side = $DIRECTION.$face;")
            assertContains(output, "int a = side.offsetX;")
            assertContains(output, "int b = $DIRECTION.$face.offsetZ;")
            assertContains(output, "int c = side.offsetY;")
            assertFalse("EnumFacing" in output)
        }
        refuse("EnumFacing.values();", "EnumFacing.getFront(x);", "int i = EnumFacing.UNKNOWN.getFrontOffsetX();",
            "EnumFacing side = EnumFacing.NORTH; consume(side);",
            "EnumFacing side = EnumFacing.NORTH; side = EnumFacing.UP;",
            "EnumFacing.UP.getFrontOffsetY();",
            "EnumFacing side = EnumFacing.NORTH; int i = side.ordinal();")
    }

    @Test fun metadataAndExplicitFlagsArePreserved() {
        for (value in 0..15) {
            val output = lower("""
                IBlockState s = Blocks.wool.getStateFromMeta($value);
                Object block = s.getBlock();
                int meta = s.getBlock().getMetaFromState(s);
                world.setBlockState(new BlockPos(x, y, z), s, 2);
            """.trimIndent())
            assertContains(output, "final net.minecraft.block.Block sBlock = Blocks.wool; final int sMeta = $value;")
            assertContains(output, "Object block = sBlock;")
            assertContains(output, "int meta = sMeta;")
            assertContains(output, "world.setBlock(x, y, z, sBlock, sMeta, 2);")
            assertFalse("IBlockState" in output)
        }
        assertContains(lower("world.setBlockState(new BlockPos(x,y,z), Blocks.wool.getStateFromMeta(3), 6);"),
            "world.setBlock(x, y, z, Blocks.wool, 3, 6);")
    }

    @Test fun refuseLossyStateAndInferredUpdates() {
        val state = "IBlockState s = Blocks.wool.getStateFromMeta(4); "
        val setter = "world.setBlockState(new BlockPos(x,y,z), s, 3);"
        refuse(state + "s.withProperty(key, val);", state + "consume(s);",
            "consume(Blocks.stone.getDefaultState());",
            state + "int meta = other.getMetaFromState(s);",
            state + "int sMeta = 0; " + setter,
            state + setter.replace(", 3", ""), state + setter.replace(", 3", ", next()"),
            state.replace("(4)", "(16)") + setter, state.replace("(4)", "(x)") + setter,
            state.replace("wool", "stone") + setter, state.replace("Blocks.wool", "arbitrary") + setter,
            "IBlockState s = world.getBlockState(new BlockPos(x,y,z)); " + setter)
    }

    @Test fun fmlDeclarationRequiresExactLiteralAttributes() {
        val source = """import net.minecraftforge.fml.common.Mod;
            @Mod(modid="a", version="1.8.9", acceptedMinecraftVersions="[1.8.9]") class A {}"""
        val output = JavaBackport.rewrite(source).text
        assertContains(output, "import cpw.mods.fml.common.Mod;")
        assertContains(output, """version="1.8.9", acceptedMinecraftVersions="[1.7.10]"""")
        assertFails { JavaBackport.rewrite(source.replace("[1.8.9]", "[1.8,1.9)")) }
        assertFails { JavaBackport.rewrite(source.replace("\"a\"", "ID")) }
        assertFails { JavaBackport.rewrite(source.replace("{}", "{ @Mod.EventHandler void f() {} }")) }
        assertFails { JavaBackport.rewrite(source.replace("common.Mod;", "common.Mod.EventHandler;")) }
    }
}

package com.modporter.rules.forge189to1710

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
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

    @Test fun enclosedWorldReceiversCannotHideSourceOnlyCalls() {
        val code = """import net.minecraft.world.World;
            class Sample { boolean test(World w) { return (w).isAirBlock(w.getSpawnPoint()); } }"""
        for (receiver in listOf("(w)", "((w))", "((World) w)", "(true ? w : w)", "world()"))
            assertFailsWith<Unsupported> { JavaBackport.rewrite(code.replace("(w).", "$receiver.")) }
        for (op in listOf("getTileEntity", "markBlockForUpdate", "setBlockToAir", "getBlockState", "setBlockState"))
            refuse("((world)).$op(world.getSpawnPoint());")
        refuse("consume((world)::isAirBlock);", "consume(World::getBlockState);")
        assertContains(lower("((world)).isAirBlock((new BlockPos(x, y, z)));"), "world.isAirBlock(x, y, z);")
    }

    @Test fun receiverBindingsAreLexicalForWorldAndBlock() {
        val source = """
            import net.minecraft.world.World;
            import net.minecraft.block.Block;
            class Sample {
                World w;
                Block b;
                boolean test(Other w, Other b) { b.getDefaultState(); return (w).isAirBlock(1); }
                void local() { Other w = new Other(); w.isAirBlock(1); }
            }
            class Other {
                boolean isAirBlock(int i) { return true; }
                void getDefaultState() {}
                void same(Other w, Other b) { w.isAirBlock(1); b.getDefaultState(); }
            }
        """.trimIndent()
        assertEquals(source, JavaBackport.rewrite(source).text)
        for (bad in listOf(source.replace("(w).isAirBlock(1)", "(this.w).isAirBlock(w.getSpawnPoint())"),
            source.replace("b.getDefaultState(); return", "(this.b).getDefaultState(); return"),
            source.replace("Other w = new Other(); w.isAirBlock(1);",
                "{ Other w = new Other(); w.isAirBlock(1); } w.isAirBlock(w.getSpawnPoint());")))
            assertFailsWith<Unsupported> { JavaBackport.rewrite(bad) }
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
            assertContains(output, "final net.minecraft.block.Block sBlock = Blocks.wool; int sMeta = $value;")
            assertContains(output, "Object block = sBlock;")
            assertContains(output, "int meta = sMeta;")
            assertContains(output, "world.setBlock(x, y, z, sBlock, sMeta, 2);")
            assertFalse("IBlockState" in output)
        }
        assertContains(lower("world.setBlockState(new BlockPos(x,y,z), Blocks.wool.getStateFromMeta(3), 6);"),
            "world.setBlock(x, y, z, Blocks.wool, 3, 6);")
    }

    @Test fun metadataProjectionPreservesRuntimeStringIdentity(@TempDir root: Path) {
        val source = """
            import net.minecraft.init.Blocks;
            import net.minecraft.block.state.IBlockState;
            public class Probe {
                public static Object[] read() {
                    IBlockState s = Blocks.wool.getStateFromMeta(4);
                    return new Object[]{s.getBlock().getMetaFromState(s), ("n" + s.getBlock().getMetaFromState(s)) == "n4"};
                }
            }
        """.trimIndent()
        fun run(name: String, probe: String): List<Any?> {
            val dir = Files.createDirectory(root.resolve(name))
            val sources = mapOf(
                "Probe" to probe,
                "Blocks" to """package net.minecraft.init;
                    public class Blocks { public static final net.minecraft.block.Block wool = new net.minecraft.block.Block(); }""",
                "Block" to """package net.minecraft.block;
                    import net.minecraft.block.state.IBlockState;
                    public class Block {
                        public IBlockState getStateFromMeta(int n) { return new IBlockState(this, n); }
                        public int getMetaFromState(IBlockState s) { return s.n; }
                    }""",
                "IBlockState" to """package net.minecraft.block.state;
                    import net.minecraft.block.Block;
                    public class IBlockState {
                        public int n;
                        private Block block;
                        public IBlockState(Block b, int value) { block = b; n = value; }
                        public Block getBlock() { return block; }
                    }"""
            ).map { (type, text) -> Files.writeString(dir.resolve("$type.java"), text).toString() }
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "--release", "8", "-proc:none", "-classpath", dir.toString(), "-d", dir.toString(), *sources.toTypedArray()))
            return URLClassLoader(arrayOf(dir.toUri().toURL()), null).use { loader ->
                (loader.loadClass("Probe").getMethod("read").invoke(null) as Array<*>).toList()
            }
        }
        val lowered = JavaBackport.rewrite(source).text
        val expected = run("source", source)
        assertEquals(listOf(4, false), expected)
        assertEquals(expected, run("target", lowered))
        assertEquals(listOf(4, true), run("constant", lowered.replace("int sMeta", "final int sMeta")))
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

    private val listener = """
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLInitializationEvent;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        import net.minecraftforge.fml.common.gameevent.InputEvent;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.entity.EntityPlayerSP;
        @Mod(modid="test", version="1")
        public class Handler {
            @Mod.EventHandler public void start(FMLInitializationEvent event) {
                MinecraftForge.EVENT_BUS.register(this);
            }
            @SubscribeEvent public void key(InputEvent.KeyInputEvent event) {
                EntityPlayerSP user = Minecraft.getMinecraft().thePlayer;
                if (user != null) {
                    if (user.capabilities.isCreativeMode) user.sendChatMessage("yes");
                    else user.sendChatMessage("no");
                }
            }
        }
    """.trimIndent()

    @Test fun gameEventsUseTheLegacyFmlBusAndActualClientFieldType() {
        val output = JavaBackport.rewrite(listener)
        assertContains(output.text, "cpw.mods.fml.common.FMLCommonHandler.instance().bus().register(this);")
        assertContains(output.text, "import cpw.mods.fml.common.gameevent.InputEvent;")
        assertContains(output.text, "EntityClientPlayerMP user = Minecraft.getMinecraft().thePlayer;")
        assertContains(output.text, listener.substringAfter(".thePlayer;"))
        assertFalse("net.minecraftforge.fml" in output.text)
        assertEquals(6, output.edits.count { it.rule == Rule.KEY_INPUT })
    }

    @Test fun rejectMixedBusListenersAndUnprovenPlayers() {
        for ((before, after) in listOf(
            "class Handler" to "class Handler extends Parent",
            "class Handler" to "class Handler<cpw>",
            "import net.minecraftforge.common.MinecraftForge;" to "import other.MinecraftForge;",
            "public void key" to "public static void key",
            "@SubscribeEvent" to "@SubscribeEvent(receiveCanceled=true)",
            "KeyInputEvent" to "MouseInputEvent",
            "register(this)" to "register(other)",
            "register(this)" to "register(this); MinecraftForge.EVENT_BUS.register(this)",
            "FMLInitializationEvent event" to "FMLInitializationEvent MinecraftForge",
            "if (user" to "consume(event); if (user",
            "if (user" to "consume(user); if (user",
            "Minecraft.getMinecraft().thePlayer" to "otherPlayer()",
            "EntityPlayerSP user" to "EntityPlayerSP Minecraft",
            "user.sendChatMessage(\"yes\")" to "user.sendChatMessage(toString())",
            "@SubscribeEvent public" to "@SubscribeEvent public void another(Other event) {} @SubscribeEvent public"
        )) assertFails(after) { JavaBackport.rewrite(listener.replace(before, after)) }
    }

    private val clientMod = """
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.settings.GameSettings;
        import net.minecraft.client.settings.KeyBinding;
        import net.minecraftforge.client.event.RenderGameOverlayEvent;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.fml.client.registry.ClientRegistry;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLInitializationEvent;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        import net.minecraftforge.fml.common.gameevent.InputEvent;
        import net.minecraftforge.fml.common.gameevent.TickEvent;
        import org.lwjgl.input.Keyboard;

        @Mod(modid = DemoClientMod.MODID, name = DemoClientMod.NAME, version = DemoClientMod.VERSION,
             clientSideOnly = true, acceptedMinecraftVersions = "[1.8.9]")
        public class DemoClientMod {
            public static final String MODID = "democlient";
            public static final String NAME = "Demo Client";
            public static final String VERSION = "1.0.0";
            private static KeyBinding toggleKey;
            private boolean active;

            @Mod.EventHandler
            public void init(FMLInitializationEvent event) {
                toggleKey = new KeyBinding("Toggle", Keyboard.KEY_R, "Demo");
                ClientRegistry.registerKeyBinding(toggleKey);
                MinecraftForge.EVENT_BUS.register(this);
            }

            @SubscribeEvent
            public void onKey(InputEvent.KeyInputEvent event) {
                if (toggleKey.isPressed()) active = !active;
            }

            @SubscribeEvent
            public void onTick(TickEvent.ClientTickEvent event) {
                if (event.phase != TickEvent.Phase.START) return;
                reset(Minecraft.getMinecraft());
            }

            private void reset(Minecraft mc) {
                if (mc.thePlayer == null) active = false;
            }

            @SubscribeEvent
            public void onHud(RenderGameOverlayEvent.Post event) {
                if (event.type != RenderGameOverlayEvent.ElementType.ALL) return;
                Minecraft mc = Minecraft.getMinecraft();
                if (active && mc.thePlayer != null && !mc.gameSettings.showDebugInfo) {
                    mc.fontRendererObj.drawStringWithShadow("ON", 4, 4, 0xFFFFFF);
                }
            }
        }
    """.trimIndent()

    @Test fun clientOnlyDualBusModIsolatesSideSplitsBusesAndRetargetsTypedFontRenderer() {
        val out = JavaBackport.rewrite(clientMod)
        assertContains(out.text, "acceptableRemoteVersions = \"*\"")
        assertContains(out.text, "acceptedMinecraftVersions = \"[1.7.10]\"")
        assertContains(out.text, "if (event.getSide() != cpw.mods.fml.relauncher.Side.CLIENT) return;")
        assertContains(out.text, "MinecraftForge.EVENT_BUS.register(this);")
        assertContains(out.text, "cpw.mods.fml.common.FMLCommonHandler.instance().bus().register(this);")
        assertContains(out.text, "@cpw.mods.fml.relauncher.SideOnly(cpw.mods.fml.relauncher.Side.CLIENT) private static KeyBinding toggleKey;")
        assertContains(out.text, "@cpw.mods.fml.relauncher.SideOnly(cpw.mods.fml.relauncher.Side.CLIENT) private void reset(Minecraft mc)")
        assertContains(out.text, "import cpw.mods.fml.client.registry.ClientRegistry;")
        assertContains(out.text, "import cpw.mods.fml.common.gameevent.TickEvent;")
        assertContains(out.text, "mc.fontRenderer.drawStringWithShadow(\"ON\", 4, 4, 0xFFFFFF);")
        assertFalse("net.minecraftforge.fml" in out.text)
        assertFalse("fontRendererObj" in out.text)
        assertFalse("clientSideOnly" in out.text)
    }

    @Test fun primitiveStateCannotLinkClientCodeOnTheServer() {
        val field = "private boolean active;"
        val safe = "private boolean active = false;"
        assertContains(JavaBackport.rewrite(clientMod.replace(field, safe)).text, safe)
        for (unsafe in listOf(
            "private boolean active = Minecraft.getMinecraft().isSingleplayer();",
            "private static boolean active = Minecraft.getMinecraft().gameSettings.hideGUI;",
            "private boolean active = Keyboard.isKeyDown(Keyboard.KEY_R);"
        )) {
            val error = assertFailsWith<InvalidInput> { JavaBackport.rewrite(clientMod.replace(field, unsafe)) }
            assertContains(error.reason, "Unproven primitive initializer")
        }
    }

    @Test fun rejectUnsafeClientSideOnlyFloatDrawAndUnprovenReceivers() {
        for ((before, after) in listOf(
            "clientSideOnly = true" to "clientSideOnly = false",
            "private static KeyBinding toggleKey;" to "private static KeyBinding toggleKey = new KeyBinding(\"a\", 1, \"b\");",
            "public static final String MODID = \"democlient\";" to "public static String MODID = \"democlient\";",
            "drawStringWithShadow(\"ON\", 4, 4, 0xFFFFFF)" to "drawStringWithShadow(\"ON\", 4.5f, 4, 0xFFFFFF)",
            "mc.fontRendererObj.drawStringWithShadow" to "Minecraft.getMinecraft().fontRendererObj.drawStringWithShadow",
            "RenderGameOverlayEvent.Post event" to "OtherEvent event"
        )) assertFails(after) { JavaBackport.rewrite(clientMod.replace(before, after)) }
    }

    @Test fun sameNameTextCounterexampleLeavesUnrelatedFontRendererObjUntouched() {
        val unrelated = """
            public class OtherHud {
                public int fontRendererObj = 42;
                public String note = "Minecraft.fontRendererObj clientSideOnly = true";
                public int read(OtherHud mc) {
                    return mc.fontRendererObj;
                }
            }
        """.trimIndent()
        val out = JavaBackport.rewrite(unrelated)
        assertEquals(unrelated, out.text)
        assertTrue(out.edits.isEmpty())
    }
}

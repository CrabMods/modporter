package com.modporter.rules.forge1122to1165

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122To1165WholeModPassesTest {
    @TempDir lateinit var temp: Path
    @Test fun `only the annotated matching null capability injection field becomes writable`() {
        val src = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = src.resolve("Caps.java")
        Files.writeString(file, """
            package example;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.capabilities.CapabilityInject;
            class Caps {
                @CapabilityInject(State.class) static final Capability<State> slot = null;
                static final Capability<State> plain = null;
                @CapabilityInject(Other.class) static final Capability<State> mismatch = null;
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(file)
        assertTrue("static Capability<State> slot = null;" in text, text)
        assertTrue("static final Capability<State> plain = null;" in text, text)
        assertTrue("static final Capability<State> mismatch = null;" in text, text)
    }

    @Test fun `unbound keys use GLFW unknown and never change unrelated constructors`() {
        val src = Files.createDirectories(temp.resolve("src/main/java/sample/client"))
        val f = src.resolve("Keys.java")
        Files.writeString(f, """
            package sample.client;
            import net.minecraft.client.settings.KeyBinding;
            import org.lwjgl.input.Keyboard;
            class Keys extends KeyBinding {
                Keys(String label, int key, String group) { super(label, key, group); }
                Object binding = new KeyBinding("key.test", Keyboard.KEY_NONE, "group");
                Object other = new LocalBinding("label", 0, "group");
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        val code = Files.readString(f)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("key == 0 ? org.lwjgl.glfw.GLFW.GLFW_KEY_UNKNOWN : key" in code, code)
        assertTrue("new KeyBinding(\"key.test\", org.lwjgl.glfw.GLFW.GLFW_KEY_UNKNOWN" in code, code)
        assertTrue("new LocalBinding(\"label\", 0" in code, code)
    }

    @Test fun `armor and shield image layer suppliers participate in atlas reload only under declared ownership`() {
        val code = forge1165SpritePack("sample")
        assertTrue("LAYERS.get(id).get()" in code)
        assertTrue("file.startsWith(OWNER" in code)
        assertTrue("DATA.put(id, png(image))" in code)
        assertTrue("sheet.getSubimage" in code && "198 + 18 * (slot / 8)" in code)
    }

    @Test fun `tracking packets target the server entity even in shared tick methods`() {
        val src = Files.createDirectories(temp.resolve("src/main/java/sample"))
        Files.writeString(src.resolve("Channels.java"), """
            package sample;
            import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
            public class Channels { public static final SimpleNetworkWrapper BUS = makeChannel(); }
        """.trimIndent())
        val f = src.resolve("Sink.java")
        Files.writeString(f, """
            package sample;
            import sample.Channels;
            import net.minecraft.entity.EntityLivingBase;
            interface Sink {
                EntityLivingBase owner();
                default void update(Object message) { Channels.BUS.sendToAllTracking(message, this.owner()); }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(f)
        assertTrue("modporterTrackedEntity.world instanceof net.minecraft.world.server.ServerWorld" in text, text)
        assertTrue("TRACKING_ENTITY.with(() -> modporterTrackedEntity)" in text)
    }

    @Test fun `tile data requiring a world is read after validation without discarding base coordinates`() {
        val src = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = src.resolve("SyncTile.java")
        Files.writeString(file, """
            package example;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.world.World;
            import net.minecraft.nbt.NBTTagCompound;
            public abstract class SyncTile extends TileEntity {
                private Cache cache;
                private void initialize(World source) { this.cache = new Cache(source); }
                Cache cache() { return cache; }
                @Override protected void setWorldCreate(World w) { initialize(w); }
                @Override public void validate() { super.validate(); initialize(world); }
                @Override public void readFromNBT(NBTTagCompound data) {
                    super.readFromNBT(data);
                    cache().restore(data);
                }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = Files.readString(file)
        assertTrue("super.read(state, data)" in out && "this.modporterPendingRead = data.copy()" in out, out)
        assertTrue("cache().restore(this.modporterPendingRead)" in out && "cache().restore(data)" in out, out)
    }

    @Test fun `required predecessor finishes deferred setup before dependent initialization`() {
        val src = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = src.resolve("Dependent.java")
        Files.writeString(file, """
            package example;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLInitializationEvent;
            @Mod(modid="dependent", dependencies="required-after:foundation")
            public class Dependent {
                @Mod.EventHandler public void load(FMLInitializationEvent e) { configure(e); }
            }
        """.trimIndent())
        val result = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = Files.readString(file)
        assertTrue("InterModEnqueueEvent modporterEvent" in out, out)
        assertTrue("modporterPending_load_FMLInitializationEvent = modporterLifecycleTask" in out, out)
    }

    @Test fun `self drops bind registered block items and custom factories retain their predicate`() {
        val src = Files.createDirectories(temp.resolve("src/main/java/example"))
        val assets = Files.createDirectories(temp.resolve("src/main/resources/assets/demo"))
        Files.writeString(src.resolve("Demo.java"), """
            package example;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid="demo") public class Demo {}
        """.trimIndent())
        Files.writeString(src.resolve("PredicateFactory.java"), "package example; public class PredicateFactory {}")
        Files.writeString(Files.createDirectories(assets.resolve("recipes")).resolve("_factories.json"),
            """{"ingredients":{"held":"example.PredicateFactory"}}""")
        Files.writeString(Files.createDirectories(assets.resolve("blockstates")).resolve("stool.json"),
            """{"variants":{"normal":{"model":"demo:stool"}}}""")
        val result = Forge1122To1165ResourcesAndDatapackPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val emitted = Files.readString(src.resolve("ModporterLegacyData.java"))
        assertTrue("new example.PredicateFactory()" in emitted && "delegate.test(stack)" in emitted, emitted)
        assertTrue("state.getBlock().asItem()" in emitted, emitted)
        val table = Files.readString(temp.resolve("src/main/resources/data/demo/loot_tables/blocks/stool.json"))
        assertTrue("demo:modporter/self" in table && "minecraft:survives_explosion" in table, table)
    }

    @Test fun `legacy dimension registration binds the declared provider and isolates its save`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("Worlds.java")
        Files.writeString(file, """
            package example;
            import net.minecraft.world.WorldProvider;
            import net.minecraft.world.DimensionType;
            import net.minecraftforge.common.DimensionManager;
            public class Worlds {
                public static class Cavern extends WorldProvider {}
                static void register() {
                    DimensionType kind = DimensionType.register("Cavern", "_deep", 23, Cavern.class, false);
                    DimensionManager.registerDimension(44, kind);
                }
            }
        """.trimIndent())
        val other = folder.resolve("Other.java")
        Files.writeString(other, """
            package example;
            class Other {
                static class DimensionType {}
                void use() { DimensionType.register("external", "_other", 42, Other.class, false); }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val source = Files.readString(file)
        assertTrue("ModporterDimensions.declare(" in source && "Cavern::new" in source, source)
        assertFalse("ModporterDimensions" in Files.readString(other))
        val helper = Files.walk(temp).use { files -> files.filter { it.fileName.toString() == "ModporterDimensions.java" }.findFirst().get() }
        val runtime = Files.readString(helper)
        assertTrue("new ServerWorld(" in runtime && "source.generateChunk(x, z)" in runtime)
        assertTrue("save.getDimensionFolder(key)" in runtime && "world.save(null, true, false)" in runtime)
        assertTrue("ModporterDimensions.open(server, dim)" in Files.readString(helper.resolveSibling("ModporterLegacyWorldCompat.java")))
        assertTrue("ModporterDimensions.register(id, type)" in Files.readString(helper.resolveSibling("ModporterLegacyLoader.java")))
        assertTrue("field_71310_m" in Files.readString(temp.resolve("src/main/resources/META-INF/accesstransformer.cfg")))
    }

    @Test fun `registration and active camera reads use public APIs without consuming other maps`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("Triggers.java")
        Files.writeString(file, """
            package example;
            import java.lang.reflect.Field;
            import java.util.Map;
            import net.minecraft.advancements.CriteriaTriggers;
            import net.minecraft.client.renderer.ActiveRenderInfo;
            import net.minecraft.util.math.Vec3d;
            import net.minecraftforge.fml.relauncher.ReflectionHelper;
            class Triggers {
                static Trigger T;
                static void init() {
                    Map map = ReflectionHelper.getPrivateValue(CriteriaTriggers.class, null, "REGISTRY", "field_192139_s");
                    map.put(T.getId(), T);
                }
                static void other() {
                    Map map = ReflectionHelper.getPrivateValue(CriteriaTriggers.class, null, "REGISTRY", "field_192139_s");
                    map.put(customId(), T);
                }
                private static final Field camera;
                static {
                    camera = ReflectionHelper.findField(ActiveRenderInfo.class, "position", "field_178811_e");
                    camera.setAccessible(true);
                }
                void render() {
                    Vec3d position;
                    try { position = (Vec3d) camera.get(null); }
                    catch (IllegalAccessException e) { return; }
                }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        val text = Files.readString(file)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("CriteriaTriggers.register(T)" in text, text)
        assertTrue("map.put(customId(), T)" in text, text)
        assertTrue("getActiveRenderInfo().getProjectedView()" in text && "camera.get(null)" !in text, text)
    }

    @Test fun `only closed biome name readers migrate to typed registry paths`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("Names.java")
        val input = """
            package example;
            import java.lang.reflect.Field;
            import net.minecraft.world.biome.Biome;
            import net.minecraftforge.fml.relauncher.ReflectionHelper;
            class Names {
                public static Field stored;
                public static String name(Biome b) {
                    try { return (String) stored.get(b); }
                    catch (IllegalAccessException e) { throw new IllegalStateException(); }
                }
                public static void init() {
                    stored = ReflectionHelper.findField(Biome.class, "biomeName", "field_76791_y");
                    if (stored == null) throw new IllegalStateException();
                }
            }
        """.trimIndent()
        Files.writeString(file, input)
        val pass = Forge1122To1165TypedApiPass(null)
        val result = pass.apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(file)
        assertTrue("modporterBiome.getRegistryName()" in text && "stored.apply(b)" in text, text)
        Files.writeString(file, input)
        Files.writeString(folder.resolve("Consumer.java"), "package example; class Consumer { Object o = Names.stored; }")
        pass.apply(temp)
        assertFalse("stored.apply(" in Files.readString(file))
    }

    @Test fun `one verified inventory atlas slot selects the original standard icon`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("Slow.java")
        Files.writeString(file, """
            package example;
            import net.minecraft.potion.Potion;
            class Slow extends Potion {
                Slow() { super(true, 5926017); this.setIconIndex(1, 0); }
            }
            class Unrelated {
                Unrelated() { this.setIconIndex(1, 0); }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(file)
        assertTrue("minecraft:textures/mob_effect/slowness.png" in text.substringBefore("class Unrelated"), text)
        assertFalse("modporterEffectIcon" in text.substringAfter("class Unrelated"), text)
    }

    @Test fun `stitch event maps carry real sprite frames into client resources only for the matching event`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("Sprites.java")
        Files.writeString(file, """
            package example;
            import net.minecraftforge.client.event.TextureStitchEvent;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            class Sprites extends TextureAtlasSprite {
                void setup(TextureStitchEvent.Pre e) { Object map = e.getMap().mapRegisteredSprites; }
            }
        """.trimIndent())
        val pass = Forge1122To1165TypedApiPass(null)
        val result = pass.apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val helper = Files.walk(temp).use { paths -> paths.filter { it.fileName.toString() == "ModporterLegacyModels.java" }.findFirst().get() }
        val text = Files.readString(helper)
        assertTrue("SpritePack.install()" in text && "sprite.load(manager, id" in text && "image.setRGB(" in text, text)
        assertFalse("metaItemNamespaces" in text)
        assertTrue("getMapRegisteredSprites(e.getMap())" in Files.readString(file))
    }

    @Test fun `client connection subscribers are stripped on dedicated servers while common handlers remain`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("Handlers.java")
        Files.writeString(file, """
            package example;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent;
            import net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;
            class Handlers {
                @SubscribeEvent public void closed(LoggedOutEvent event) {}
                @SubscribeEvent public void common(PlayerLoggedOutEvent event) {}
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(file)
        assertTrue("OnlyIn(" in text.substringBefore("void closed("), text)
        assertFalse("OnlyIn(" in text.substringAfter("void closed("), text)
    }

    @Test fun `block update uses the matching state and a server world only for game types`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("BlockTicks.java")
        Files.writeString(file, """
            package example;
            import net.minecraft.world.World;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.math.BlockPos;
            class BlockTicks {
                void run(World w, BlockPos pos, IBlockState state, IBlockState other, Custom local) {
                    state.getBlock().updateTick(w, pos, state, w.rand);
                    state.getBlock().updateTick(w, pos, other, w.rand);
                    local.getBlock().updateTick(w, pos, local, w.rand);
                }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(file)
        assertTrue("state.tick((net.minecraft.world.server.ServerWorld) w, pos, w.rand)" in text, text)
        assertTrue("state.getBlock().updateTick(w, pos, other, w.rand)" in text, text)
        assertTrue("local.getBlock().updateTick(w, pos, local, w.rand)" in text, text)
    }

    @Test fun `coal data one selects charcoal in guarded registry lookups only`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("Ingredients.java")
        Files.writeString(file, """
            package example;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.ResourceLocation;
            class Ingredients {
                public static ItemStack resolve(final ResourceLocation id, final int damage) {
                    final Item value = Item.REGISTRY.getObject(id);
                    if (value == null) return null;
                    final ItemStack result;
                    if (damage == -1) {
                        result = new ItemStack(value);
                    } else {
                        result = new ItemStack(value, 1, damage);
                        if (result.getMetadata() != damage) throw new IllegalStateException();
                    }
                    return result;
                }
                public static ItemStack other(final Item value, final int damage) {
                    return new ItemStack(value, 1, damage);
                }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(file)
        assertTrue("damage == 1 ? net.minecraft.item.Items.CHARCOAL" in text, text)
        assertTrue("result.getItem() == net.minecraft.item.Items.CHARCOAL ? 1 : result.getDamage()" in text, text)
        assertFalse("CHARCOAL" in text.substringAfter("ItemStack other("), text)
    }


    @Test fun `legacy wood items and vanilla atlas names retain ownership`() {
        val ids = mapOf("wooden_button" to "oak_button", "trapdoor" to "oak_trapdoor",
            "fence" to "oak_fence", "wooden_pressure_plate" to "oak_pressure_plate", "fence_gate" to "oak_fence_gate")
        for ((old, current) in ids) {
            assertEquals("minecraft:$current", Forge1122To1165ResourcesAndDatapackPass.flattenLegacyVanillaItemId("minecraft:$old"))
            assertEquals("sample:$old", Forge1122To1165ResourcesAndDatapackPass.flattenLegacyVanillaItemId("sample:$old"))
        }
        val models = Files.createDirectories(temp.resolve("src/main/resources/assets/sample/models/block"))
        val file = models.resolve("test.json")
        Files.writeString(file, """{"textures":{"a":"minecraft:blocks/wool_colored_purple","b":"minecraft:blocks/wool_colored_silver","c":"sample:blocks/wool_colored_black","d":"items/fish_cod_raw","e":"blocks/planks_big_oak"}}""")
        val result = Forge1122To1165ResourcesAndDatapackPass().apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val tex = Json.parseToJsonElement(Files.readString(file)).jsonObject.getValue("textures").jsonObject
        assertEquals("minecraft:block/purple_wool", tex["a"]!!.jsonPrimitive.content)
        assertEquals("minecraft:block/light_gray_wool", tex["b"]!!.jsonPrimitive.content)
        assertEquals("sample:block/wool_colored_black", tex["c"]!!.jsonPrimitive.content)
        assertEquals("minecraft:item/cod", tex["d"]!!.jsonPrimitive.content)
        assertEquals("minecraft:block/dark_oak_planks", tex["e"]!!.jsonPrimitive.content)
    }

    @Test fun `packet registration keeps a common entry point and isolates client world code`() {
        val folder = Files.createDirectories(temp.resolve("src/main/java/example"))
        val file = folder.resolve("ViewPacket.java")
        Files.writeString(file, """
            package example;
            import net.minecraft.network.PacketBuffer;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.client.world.ClientWorld;
            class ViewPacket extends Base {
                @Override public void handle(PacketBuffer buffer, PlayerEntity player) {
                    ClientWorld view = Views.open(buffer.readInt());
                    if (view != null) Views.update(view);
                }
                public void unrelated(PacketBuffer buffer, PlayerEntity player) {
                    ClientWorld other = Views.open(0);
                }
            }
        """.trimIndent())
        val result = Forge1122To1165TypedApiPass(null).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = Files.readString(file)
        assertTrue("private void modporterClient_handle(" in text, text)
        assertTrue("this.modporterClient_handle(buffer, player)" in text, text)
        assertTrue("OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)" in text, text)
        assertFalse("modporterClient_unrelated" in text, text)
    }


    @Test
    fun `gradle build pass upgrades wrapper, buildscript, api root, and access transformer`() {
        val project = temp.resolve("mod-a")
        Files.createDirectories(project.resolve("src/api/java/com/example/api"))
        Files.createDirectories(project.resolve("src/main/java/com/example/samplemod"))
        Files.createDirectories(project.resolve("src/main/resources/META-INF"))
        Files.createDirectories(project.resolve("gradle/wrapper"))
        Files.createDirectories(project.resolve("libs"))

        Files.writeString(project.resolve("build.gradle"), """
            group = 'com.example.samplemod'
            version = '2.1.0'
            archivesBaseName = 'samplemod'
        """.trimIndent())
        Files.writeString(project.resolve("gradle/wrapper/gradle-wrapper.properties"), "distributionUrl=https\\://services.gradle.org/distributions/gradle-4.9-bin.zip\n")
        Files.writeString(project.resolve("src/main/resources/META-INF/samplemod_at.cfg"), "public net.minecraft.entity.EntityLiving field_70714_bg\n")
        Files.writeString(project.resolve("libs/helper-1.0.jar"), "stub")
        Files.writeString(project.resolve("src/main/java/com/example/samplemod/SampleMod.java"), """
            package com.example.samplemod;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "samplemod", name = "Sample Mod", version = "2.1.0")
            public class SampleMod {}
        """.trimIndent())

        val result = Forge1122To1165GradleBuildPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val updatedBuild = Files.readString(project.resolve("build.gradle"))
        assertTrue("net.minecraftforge.gradle' version '[6.0,6.2)'" in updatedBuild, updatedBuild)
        assertTrue("snapshot', version: '20210309-1.16.5'" in updatedBuild, updatedBuild)
        assertTrue("forge:1.16.5-36.2.42'" in updatedBuild, updatedBuild)
        assertTrue("srcDir 'src/api/java'" in updatedBuild, updatedBuild)
        assertTrue("modporterExternalApi files('libs/helper-1.0.jar')" in updatedBuild, updatedBuild)
        assertTrue("remapLegacyApiJars" in updatedBuild, updatedBuild)
        assertTrue("META-INF/accesstransformer.cfg" in updatedBuild, updatedBuild)
        val at = Files.readString(project.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("public net.minecraft.entity.MobEntity field_70714_bg" in at, at)
        assertFalse(Files.exists(project.resolve("src/main/resources/META-INF/samplemod_at.cfg")))
    }

    @Test
    fun `mods toml and bootstrap pass rewrites Mod, Instance, SidedProxy, and EventHandler`() {
        val project = temp.resolve("mod-b")
        Files.createDirectories(project.resolve("src/main/java/com/example/demo"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(project.resolve("src/main/resources/mcmod.info"), """
            [{"modid":"demomod","name":"Demo Mod","description":"Generic test mod","version":"1.2.3","authorList":["AuthorOne"]}]
        """.trimIndent())
        Files.writeString(project.resolve("src/main/resources/pack.mcmeta"), """{"pack":{"description":"Demo","pack_format":3}}""")
        val modFile = project.resolve("src/main/java/com/example/demo/DemoMod.java")
        Files.writeString(modFile, """
            package com.example.demo;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.SidedProxy;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
            @Mod(modid = "demomod", name = "Demo Mod", version = "1.2.3")
            public class DemoMod {
                @Mod.Instance
                public static DemoMod instance;
                @SidedProxy(clientSide = "com.example.demo.ClientProxy", serverSide = "com.example.demo.CommonProxy")
                public static CommonProxy proxy;
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    event.getModLog().info("boot");
                }
                @Mod.EventHandler
                public void serverStart(FMLServerStartingEvent event) {}
            }
        """.trimIndent())

        val result = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val toml = Files.readString(project.resolve("src/main/resources/META-INF/mods.toml"))
        assertTrue("modId=\"demomod\"" in toml, toml)
        assertTrue("loaderVersion=\"[36,)\"" in toml, toml)
        assertTrue("authors=\"AuthorOne\"" in toml, toml)
        val pack = Files.readString(project.resolve("src/main/resources/pack.mcmeta"))
        assertEquals(6, Json.parseToJsonElement(pack).jsonObject["pack"]!!.jsonObject["pack_format"]!!.jsonPrimitive.content.toInt())
        val javaOut = Files.readString(modFile)
        assertTrue("@Mod(\"demomod\")" in javaOut, javaOut)
        assertTrue("ModporterClientProxyCreator" in javaOut, javaOut)
        assertTrue("DistExecutor.unsafeRunForDist(() -> ModporterClientProxyCreator.supplier(), () -> ModporterServerProxyCreator.supplier())" in javaOut, javaOut)
        assertTrue("FMLJavaModLoadingContext.get().getModEventBus()" in javaOut, javaOut)
        assertTrue("FMLCommonSetupEvent" in javaOut, javaOut)
        assertTrue("LogManager.getLogger(DemoMod.class)" in javaOut, javaOut)
    }

    @Test
    fun `typed api pass rewrites Block, Entity, EntityModel, IMessage, and GuiContainer generically`() {
        val project = temp.resolve("mod-c")
        val pkgDir = project.resolve("src/main/java/com/example/generic")
        Files.createDirectories(pkgDir)

        val blockFile = pkgDir.resolve("CustomBlock.java")
        Files.writeString(blockFile, """
            package com.example.generic;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.EnumHand;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public class CustomBlock extends Block {
                public CustomBlock() {
                    super(Material.ROCK);
                    this.setHardness(2.0F);
                    this.setResistance(5.0F);
                }
                @Override
                public boolean onBlockActivated(World worldIn, BlockPos pos, IBlockState state, EntityPlayer playerIn, EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ) {
                    return true;
                }
            }
        """.trimIndent())

        val entityFile = pkgDir.resolve("CritterEntity.java")
        Files.writeString(entityFile, """
            package com.example.generic;
            import net.minecraft.entity.SharedMonsterAttributes;
            import net.minecraft.entity.passive.EntityAnimal;
            import net.minecraft.world.World;
            public class CritterEntity extends EntityAnimal {
                public CritterEntity(World worldIn) {
                    super(worldIn);
                    this.setSize(0.6F, 0.8F);
                }
                @Override
                protected void applyEntityAttributes() {
                    this.getEntityAttribute(SharedMonsterAttributes.MAX_HEALTH).setBaseValue(12.0D);
                }
            }
        """.trimIndent())

        val packetFile = pkgDir.resolve("PingPacket.java")
        Files.writeString(packetFile, """
            package com.example.generic;
            import io.netty.buffer.ByteBuf;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            public class PingPacket implements IMessage, IMessageHandler<PingPacket, IMessage> {
                public int value;
                @Override public void fromBytes(ByteBuf buf) { this.value = buf.readInt(); }
                @Override public void toBytes(ByteBuf buf) { buf.writeInt(this.value); }
                @Override public IMessage onMessage(PingPacket message, MessageContext ctx) {
                    int x = message.value;
                    return null;
                }
            }
        """.trimIndent())

        val result = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val blockOut = Files.readString(blockFile)
        assertTrue("AbstractBlock.Properties.create(Material.ROCK).hardnessAndResistance(2.0F, 5.0F)" in blockOut, blockOut)
        assertTrue("ActionResultType onBlockActivated(" in blockOut, blockOut)
        assertTrue("BlockRayTraceResult hit" in blockOut, blockOut)
        assertTrue("ActionResultType.SUCCESS" in blockOut, blockOut)

        val entityOut = Files.readString(entityFile)
        assertTrue("EntityType<? extends CritterEntity> type, World worldIn" in entityOut, entityOut)
        assertTrue("createAttributes()" in entityOut, entityOut)
        assertTrue("MobEntity.func_233666_p_().createMutableAttribute(net.minecraft.entity.ai.attributes.Attributes.MAX_HEALTH, 12.0D)" in entityOut, entityOut)

        val packetOut = Files.readString(packetFile)
        assertTrue("PacketBuffer buf" in packetOut, packetOut)
        assertTrue("public static void encode(" in packetOut, packetOut)
        assertTrue("public static PingPacket decode(" in packetOut, packetOut)
        assertTrue("public static void handle(" in packetOut, packetOut)
        assertTrue("enqueueWork" in packetOut, packetOut)
    }

    @Test
    fun `typed api pass emits ModporterModBusRegistrations for TileEntityType, EntityType, ItemBlock, and anonymous ItemGroup`() {
        val project = temp.resolve("mod-reg")
        val pkgDir = project.resolve("src/main/java/com/example/regmod")
        Files.createDirectories(pkgDir)

        val modFile = pkgDir.resolve("RegMod.java")
        Files.writeString(modFile, """
            package com.example.regmod;
            import net.minecraft.creativetab.CreativeTabs;
            import net.minecraft.item.ItemBlock;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.registry.EntityRegistry;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            @Mod(modid = RegMod.MOD_ID, version = "1.0.0")
            public class RegMod {
                public static final String MOD_ID = "regmod";
                public static final CreativeTabs TAB = new CreativeTabs("regmod") {
                    @Override public ItemStack getTabIconItem() { return ItemStack.EMPTY; }
                };
                public void preInit() {
                    GameRegistry.registerTileEntity(TileA.class, new ResourceLocation(MOD_ID, "tile_a"));
                    EntityRegistry.registerModEntity(new ResourceLocation(MOD_ID, "mob_a"), MobA.class, "mob_a", 0, this, 64, 3, true);
                }
            }
        """.trimIndent())
        Files.writeString(pkgDir.resolve("TileA.java"), "package com.example.regmod; import net.minecraft.tileentity.TileEntity; public class TileA extends TileEntity {}")
        Files.writeString(pkgDir.resolve("MobA.java"), """
            package com.example.regmod;
            import net.minecraft.entity.passive.EntityAnimal;
            import net.minecraft.entity.EntityAgeable;
            import net.minecraft.world.World;
            public class MobA extends EntityAnimal {
                public MobA(World w) { super(w); this.setSize(0.5F, 0.7F); }
                @Override protected void initEntityAI() { this.tasks.addTask(0, null); }
                @Override public EntityAgeable createChild(EntityAgeable a) { return null; }
            }
        """.trimIndent())

        val result = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val registrar = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("TileEntityType.Builder.create(com.example.regmod.TileA::new" in registrar, registrar)
        assertTrue("EntityType.Builder.<com.example.regmod.MobA>create(com.example.regmod.MobA::new" in registrar, registrar)
        assertTrue("EntityAttributeCreationEvent" in registrar, registrar)
        assertTrue("RegMod.MOD_ID" in registrar, registrar)
        assertTrue("createIcon()" in Files.readString(modFile), Files.readString(modFile))
        val mobOut = Files.readString(pkgDir.resolve("MobA.java"))
        assertTrue("registerGoals()" in mobOut && "goalSelector" in mobOut, mobOut)
        assertTrue("createChild(net.minecraft.world.server.ServerWorld worldIn, net.minecraft.entity.AgeableEntity a)" in mobOut, mobOut)
    }

    @Test
    fun `resources pass converts lang, forge_marker blockstates, models, recipes, and loot tables`() {
        val project = temp.resolve("mod-d")
        val assets = project.resolve("src/main/resources/assets/examplemod")
        Files.createDirectories(assets.resolve("lang"))
        Files.createDirectories(assets.resolve("blockstates"))
        Files.createDirectories(assets.resolve("models/block"))
        Files.createDirectories(assets.resolve("textures/block"))
        Files.createDirectories(assets.resolve("recipes"))

        Files.writeString(assets.resolve("lang/en_US.lang"), "tile.examplemod.pedestal.name=Pedestal\n")
        Files.writeString(assets.resolve("blockstates/pedestal.json"), """
            {
              "forge_marker": 1,
              "defaults": {"model": "pedestal"},
              "variants": {"normal": [{}], "inventory": [{}]}
            }
        """.trimIndent())
        Files.writeString(assets.resolve("models/block/pedestal.json"), """
            {
              "parent": "block/cube_all",
              "textures": {"all": "blocks/planks_oak"}
            }
        """.trimIndent())
        Files.writeString(assets.resolve("recipes/pedestal.json"), """
            {
              "type": "forge:ore_shaped",
              "pattern": ["III"],
              "key": {"I": {"type": "forge:ore_dict", "ore": "ingotIron"}},
              "result": {"item": "examplemod:pedestal"}
            }
        """.trimIndent())

        val result = Forge1122To1165ResourcesAndDatapackPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(Files.exists(assets.resolve("lang/en_us.json")))
        val bs = Files.readString(assets.resolve("blockstates/pedestal.json"))
        assertFalse("forge_marker" in bs, bs)
        assertTrue("examplemod:block/pedestal" in bs, bs)
        val model = Files.readString(assets.resolve("models/block/pedestal.json"))
        assertTrue("minecraft:block/oak_planks" in model, model)
        val recipe = project.resolve("src/main/resources/data/examplemod/recipes/pedestal.json")
        assertTrue(Files.exists(recipe))
        assertTrue("forge:ingots/iron" in Files.readString(recipe))
        val loot = project.resolve("src/main/resources/data/examplemod/loot_tables/blocks/pedestal.json")
        assertTrue(Files.exists(loot))
    }

    @Test
    fun `legacy config, GuiFactory, helper entities, ItemFood, addPropertyOverride, Particle, and smelting datagen migrate cleanly`() {
        val project = temp.resolve("mod-e")
        val pkgDir = project.resolve("src/main/java/com/example/legacy")
        Files.createDirectories(pkgDir)
        Files.writeString(project.resolve("build.properties"), "mod_version=2.3.4\n")

        val modFile = pkgDir.resolve("ExampleLegacyMod.java")
        Files.writeString(modFile, """
            package com.example.legacy;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            @Mod(modid = ExampleLegacyMod.MOD_ID, version = "@MOD_VERSION@")
            public class ExampleLegacyMod {
                public static final String MOD_ID = "examplelegacy";
                @Mod.Instance(MOD_ID)
                public static ExampleLegacyMod instance;
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    event.getModConfigurationDirectory();
                    ExampleCfg.init(null);
                    ExampleInit.init();
                }
            }
        """.trimIndent())

        Files.writeString(pkgDir.resolve("ExampleCfg.java"), """
            package com.example.legacy;
            import java.io.File;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.fml.client.event.ConfigChangedEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            public class ExampleCfg {
                public static Configuration config;
                public static boolean enabled;
                public static void init(File f) {
                    config = new Configuration(f);
                    enabled = config.getBoolean("Enable", "General", true, "desc");
                }
                @SubscribeEvent
                public void onChanged(ConfigChangedEvent.OnConfigChangedEvent e) {}
            }
        """.trimIndent())

        Files.writeString(pkgDir.resolve("ExampleGuiFactory.java"), """
            package com.example.legacy;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraftforge.fml.client.DefaultGuiFactory;
            public class ExampleGuiFactory extends DefaultGuiFactory {
                public ExampleGuiFactory() { super(ExampleLegacyMod.MOD_ID, "Example"); }
                @Override public GuiScreen createConfigGui(GuiScreen parent) { return null; }
            }
        """.trimIndent())

        Files.writeString(pkgDir.resolve("ExampleInit.java"), """
            package com.example.legacy;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.EnumCreatureType;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemFood;
            import net.minecraft.item.ItemStack;
            import net.minecraft.potion.PotionEffect;
            import net.minecraft.init.MobEffects;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.world.biome.Biome;
            import net.minecraftforge.fml.common.registry.EntityRegistry;
            import net.minecraftforge.fml.common.registry.ForgeRegistries;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            import net.minecraftforge.oredict.OreDictionary;
            public class ExampleInit {
                public static Item rawItem;
                public static Item cookedItem;
                public static void init() {
                    rawItem = new ItemFood(2, 0.3F, true).setPotionEffect(new PotionEffect(MobEffects.HUNGER, 20, 0), 0.3F);
                    rawItem.setRegistryName("raw_item");
                    rawItem.setCreativeTab(null);
                    ForgeRegistries.ITEMS.register(rawItem);
                    cookedItem = new Item();
                    cookedItem.setRegistryName("cooked_item");
                    ForgeRegistries.ITEMS.register(cookedItem);
                    GameRegistry.addSmelting(rawItem, new ItemStack(cookedItem), 0.35F);
                    OreDictionary.registerOre("listAllmeatraw", rawItem);
                    regEntity(ExampleMoth.class, "examplelegacy.moth", 1);
                }
                private static void regEntity(Class<? extends EntityLiving> cls, String name, int id) {
                    ResourceLocation rl = new ResourceLocation(ExampleLegacyMod.MOD_ID, name);
                    EntityRegistry.registerModEntity(rl, cls, name, id, ExampleLegacyMod.instance, 64, 3, true);
                    EntityRegistry.registerEgg(rl, 0x111111, 0x222222);
                }
                public static void addBiome(Biome biome) {
                    biome.getSpawnableList(EnumCreatureType.AMBIENT).add(new Biome.SpawnListEntry(ExampleMoth.class, 5, 1, 2));
                }
            }
        """.trimIndent())

        Files.writeString(pkgDir.resolve("ExampleItem.java"), """
            package com.example.legacy;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.item.IItemPropertyGetter;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.text.translation.I18n;
            import net.minecraft.world.World;
            public class ExampleItem extends Item {
                public ExampleItem() {
                    this.maxStackSize = 1;
                    this.addPropertyOverride(new ResourceLocation("mode"), new IItemPropertyGetter() {
                        @Override public float apply(ItemStack stack, World world, EntityLivingBase entity) { return 1.0F; }
                    });
                }
                @Override public String getItemStackDisplayName(ItemStack stack) {
                    return I18n.translateToLocal("item.example.name");
                }
            }
        """.trimIndent())

        Files.writeString(pkgDir.resolve("ExampleMoth.java"), """
            package com.example.legacy;
            import net.minecraft.entity.IEntityLivingData;
            import net.minecraft.entity.passive.EntityAmbientCreature;
            import net.minecraft.entity.passive.EntityFlying;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.util.EnumHand;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.World;
            public class ExampleMoth extends EntityAmbientCreature implements EntityFlying {
                public ExampleMoth(World worldIn) { super(worldIn); this.setSize(0.5F, 0.5F); }
                @Override public boolean processInteract(EntityPlayer p, EnumHand h) {
                    double px = this.posX;
                    this.motionY *= 0.5D;
                    this.setDead();
                    return px > 0;
                }
                @Override public IEntityLivingData onInitialSpawn(DifficultyInstance d, IEntityLivingData l) { return super.onInitialSpawn(d, l); }
            }
        """.trimIndent())

        Files.writeString(pkgDir.resolve("ExampleTrailFX.java"), """
            package com.example.legacy;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            public class ExampleTrailFX extends Particle {
                public ExampleTrailFX(World world, double x, double y, double z) {
                    super(world, x, y, z, 0, 0, 0);
                    this.particleTextureIndexX = 2;
                    this.particleMaxAge = 10;
                }
                @Override public int getFXLayer() { return 2; }
                @Override public void onUpdate() { if (this.particleAge++ >= this.particleMaxAge) this.setExpired(); }
                @Override public void renderParticle(BufferBuilder b, Entity e, float pt, float rx, float rxz, float rz, float ryz, float rxy) {
                    super.renderParticle(b, e, pt, rx, rxz, rz, ryz, rxy);
                }
            }
        """.trimIndent())

        val meta = Forge1122ProjectMetadata.inspect(project, project)
        assertEquals("2.3.4", meta.version)

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass().apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        assertTrue(Files.exists(pkgDir.resolve("ModporterLegacyConfiguration.java")))
        assertTrue(Files.exists(pkgDir.resolve("ModporterModBusRegistrations.java")))
        assertTrue(Files.exists(project.resolve("src/main/resources/data/examplelegacy/recipes/smelting_cooked_item.json")))
        assertTrue(Files.exists(project.resolve("src/main/resources/data/forge/tags/items/list_allmeatraw.json")) ||
            Files.exists(project.resolve("src/main/resources/data/forge/tags/items/listAllmeatraw.json")) ||
            Files.exists(project.resolve("src/main/resources/data/forge/tags/items/list_allmeatraw.json")) ||
            Files.list(project.resolve("src/main/resources/data/forge/tags/items")).findFirst().isPresent)
        val at = Files.readString(project.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_77701_a" in at, at)

        val guiOut = Files.readString(pkgDir.resolve("ExampleGuiFactory.java"))
        assertFalse("DefaultGuiFactory" in guiOut, guiOut)
        val itemOut = Files.readString(pkgDir.resolve("ExampleItem.java"))
        assertTrue("ItemModelsProperties.registerProperty" in itemOut, itemOut)
        assertTrue("TranslationTextComponent" in itemOut, itemOut)
        val mothOut = Files.readString(pkgDir.resolve("ExampleMoth.java"))
        assertTrue("IFlyingAnimal" in mothOut, mothOut)
        assertTrue("getEntityInteractionResult" in mothOut, mothOut)
        assertTrue("this.getPosX()" in mothOut, mothOut)
        assertTrue("this.setMotion(" in mothOut, mothOut)
        val fxOut = Files.readString(pkgDir.resolve("ExampleTrailFX.java"))
        assertTrue("SpriteTexturedParticle" in fxOut, fxOut)
        assertTrue("getRenderType" in fxOut && "tick()" in fxOut, fxOut)
        val registrar = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("BiomeLoadingEvent" in registrar && "queueEntity" in registrar, registrar)
    }

    @Test
    fun `resources pass upgrades textures items dir, entity loot tables on_fire flags, advancements, and lang item keys`() {
        val project = temp.resolve("mod-f")
        val assets = project.resolve("src/main/resources/assets/examplemod")
        Files.createDirectories(assets.resolve("lang"))
        Files.createDirectories(assets.resolve("textures/items"))
        Files.createDirectories(assets.resolve("loot_tables/entities"))
        Files.createDirectories(assets.resolve("advancements/recipes"))
        Files.writeString(assets.resolve("lang/en_US.lang"), "item.charm.name=Lucky Charm\n")
        Files.write(assets.resolve("textures/items/charm.png"), byteArrayOf(1, 2, 3))
        Files.writeString(assets.resolve("loot_tables/entities/moth.json"), """
            {
              "pools": [{
                "rolls": 1,
                "entries": [{
                  "type": "item",
                  "name": "examplemod:charm",
                  "functions": [{
                    "function": "furnace_smelt",
                    "conditions": [{"condition": "entity_properties", "entity": "this", "properties": {"on_fire": true}}]
                  }]
                }]
              }]
            }
        """.trimIndent())
        Files.writeString(assets.resolve("advancements/recipes/charm.json"), """
            {"criteria": {"c": {"trigger": "minecraft:inventory_changed", "conditions": {"items": [{"item": "minecraft:glass", "data": 0}]}}}}
        """.trimIndent())

        val result = Forge1122To1165ResourcesAndDatapackPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(Files.exists(assets.resolve("textures/item/charm.png")))
        assertFalse(Files.exists(assets.resolve("textures/items/charm.png")))
        val lang = Files.readString(assets.resolve("lang/en_us.json"))
        assertTrue("item.examplemod.charm" in lang, lang)
        val loot = Files.readString(project.resolve("src/main/resources/data/examplemod/loot_tables/entities/moth.json"))
        assertTrue("minecraft:entity" in loot && "minecraft:furnace_smelt" in loot && "is_on_fire" in loot, loot)
        assertFalse("\"on_fire\"" in loot, loot)
        val adv = Files.readString(project.resolve("src/main/resources/data/examplemod/advancements/recipes/charm.json"))
        assertFalse("\"data\"" in adv, adv)
    }

    @Test
    fun `migrates ModelQuadruped, static EnumFacing and GlStateManager calls, player pos and hitVec, entity getName, food potion, and override methods`() {
        val project = temp.resolve("mod-g")
        val pkgDir = project.resolve("src/main/java/com/example/sample")
        Files.createDirectories(pkgDir)

        Files.writeString(
            pkgDir.resolve("SampleMod.java"),
            """
            package com.example.sample;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.init.MobEffects;
            import net.minecraft.init.SoundEvents;
            import net.minecraft.item.IItemPropertyGetter;
            import net.minecraft.item.ItemFood;
            import net.minecraft.item.ItemStack;
            import net.minecraft.potion.PotionEffect;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.RayTraceResult;
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.world.World;
            import net.minecraftforge.fml.common.Mod;

            @Mod(modid = "samplemod", name = "Sample Mod", version = "1.0.0")
            public class SampleMod {
                public static final Object SNACK = new ItemFood(2, 0.3F, true)
                    .setPotionEffect(new PotionEffect(MobEffects.HUNGER, 200, 0), 0.5F);
                public static final Object SND = SoundEvents.BLOCK_SLIME_STEP;

                public Vec3d probe(World world, EntityPlayer player, RayTraceResult hit, ItemStack stack) {
                    EnumFacing[] dirs = EnumFacing.values();
                    if (stack.hasTagCompound() && stack.getTagCompound().hasKey("Tag")) {
                        Vec3d eye = new Vec3d(player.posX, player.posY, player.posZ);
                        return hit != null ? hit.hitVec : eye.addVector(1.0D, 0.0D, 0.0D);
                    }
                    return Vec3d.ZERO;
                }
            }
            """.trimIndent()
        )

        Files.writeString(
            pkgDir.resolve("SampleModel.java"),
            """
            package com.example.sample;
            import net.minecraft.client.model.ModelQuadruped;
            import net.minecraft.client.model.ModelRenderer;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.entity.Entity;

            public class SampleModel extends ModelQuadruped {
                public SampleModel() {
                    super(12, 0.0F);
                    this.head = new ModelRenderer(this, 0, 0);
                    this.leg1 = new ModelRenderer(this, 0, 16);
                }

                @Override
                public void render(Entity entityIn, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch, float scale) {
                    if (this.isChild) {
                        this.head.render(scale);
                        this.leg1.render(scale);
                    } else {
                        this.head.render(scale);
                        this.leg1.render(scale);
                    }
                }
            }
            """.trimIndent()
        )

        Files.writeString(
            pkgDir.resolve("SampleRenderer.java"),
            """
            package com.example.sample;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.entity.RenderLiving;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.util.ResourceLocation;

            public class SampleRenderer extends RenderLiving<SampleCritter> {
                public SampleRenderer(RenderManager mgr) {
                    super(mgr, new SampleModel(), 0.2F);
                }

                @Override
                public void doRender(SampleCritter entity, double x, double y, double z, float entityYaw, float partialTicks) {
                    GlStateManager.enableBlend();
                    super.doRender(entity, x, y, z, entityYaw, partialTicks);
                }

                @Override
                protected ResourceLocation getEntityTexture(SampleCritter entity) {
                    return null;
                }
            }
            """.trimIndent()
        )

        Files.writeString(
            pkgDir.resolve("SampleCritter.java"),
            """
            package com.example.sample;
            import net.minecraft.entity.passive.EntityAnimal;
            import net.minecraft.world.World;

            public class SampleCritter extends EntityAnimal {
                public SampleCritter(World world) {
                    super(world);
                }

                @Override
                public void onUpdate() {
                    super.onUpdate();
                    float w = this.width;
                    String n = this.getName();
                }

                @Override
                public void onLivingUpdate() {
                    super.onLivingUpdate();
                }

                @Override
                public void playLivingSound() {
                }
            }
            """.trimIndent()
        )

        val result = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("SampleMod.java"))
        assertTrue("EffectInstance" in modOut && "Effects.HUNGER" in modOut, modOut)
        assertTrue("BLOCK_SLIME_BLOCK_STEP" in modOut, modOut)
        assertTrue("Direction.values()" in modOut, modOut)
        assertTrue("player.getPosX()" in modOut && "hit.getHitVec()" in modOut, modOut)
        assertTrue("stack.hasTag()" in modOut && "stack.getTag().contains" in modOut && ".add(" in modOut, modOut)

        val modelOut = Files.readString(pkgDir.resolve("SampleModel.java"))
        assertTrue("extends QuadrupedModel<T>" in modelOut, modelOut)
        assertTrue("super(12, 0.0F, false, 4.0F, 8.0F, 2.0F, 2.0F, 24)" in modelOut, modelOut)
        assertTrue("this.headModel" in modelOut && "this.legBackRight" in modelOut, modelOut)

        val rendererOut = Files.readString(pkgDir.resolve("SampleRenderer.java"))
        assertTrue("RenderSystem.enableBlend()" in rendererOut, rendererOut)

        val critterOut = Files.readString(pkgDir.resolve("SampleCritter.java"))
        assertTrue("public void tick()" in critterOut && "public void livingTick()" in critterOut, critterOut)
        assertTrue("public void playAmbientSound()" in critterOut, critterOut)
        assertTrue("this.getWidth()" in critterOut && "this.getName().getString()" in critterOut, critterOut)
    }

    @Test
    fun `preserves external maven shade deps, source tokens, DummyModContainer filtering, and legacy ASMDataTable, Command, EmbeddedChannel, Model, and dynamic Registry bridges`() {
        val project = temp.resolve("mod-h")
        val pkgDir = project.resolve("src/main/java/com/example/library")
        Files.createDirectories(pkgDir)

        Files.writeString(project.resolve("gradle.properties"), "mod_version=2.4.1\nmc_ver=1.12.2\n")
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { repositories { mavenCentral() } dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            repositories {
                maven {
                    name = 'ThirdParty'
                    url = 'http://maven.example.org/releases'
                }
            }
            dependencies {
                shade group: 'org.example', name: 'expr-core', version: '1.0'
            }
            group = 'com.example.library'
            archivesBaseName = 'examplelib'
            minecraft {
                version = mc_ver + "-14.23.5.2860"
                replaceIn "com/example/library/ExampleLibMod.java"
                replace '${'$'}LIB-VER${'$'}', mod_version
            }
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("InternalCorePlugin.java"),
            """
            package com.example.library;
            import net.minecraftforge.fml.common.DummyModContainer;
            import net.minecraftforge.fml.common.ModMetadata;
            public class InternalCorePlugin extends DummyModContainer {
                public InternalCorePlugin() {
                    super(new ModMetadata());
                    getMetadata().modId = "examplecore";
                }
            }
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("BaseExampleTile.java"),
            """
            package com.example.library;
            import net.minecraft.tileentity.TileEntity;
            public abstract class BaseExampleTile extends TileEntity {}
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("ConcreteExampleTile.java"),
            """
            package com.example.library;
            import net.minecraft.nbt.NBTTagCompound;
            public class ConcreteExampleTile extends BaseExampleTile {
                @Override public void readFromNBT(NBTTagCompound tag) { super.readFromNBT(tag); }
            }
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("ExampleOrientation.java"),
            """
            package com.example.library;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.IStringSerializable;
            public enum ExampleOrientation implements IStringSerializable {
                UP_AXIS;
                public enum Side { LEFT, RIGHT }
                public static EnumFacing[] allDirs() { return EnumFacing.VALUES; }
                public int offset(EnumFacing dir) { return dir.getFrontOffsetX(); }
                @Override public String getName() { return "up"; }
                public Side localSide() { return Side.LEFT; }
            }
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("ExampleGlHelper.java"),
            """
            package com.example.library;
            import org.lwjgl.input.Mouse;
            import org.lwjgl.opengl.GL11;
            import org.lwjgl.opengl.GLContext;
            import org.lwjgl.opengl.ContextCapabilities;
            import org.lwjgl.util.vector.Vector3f;
            import java.nio.FloatBuffer;
            public class ExampleGlHelper {
                public void check(FloatBuffer buf) {
                    ContextCapabilities caps = GLContext.getCapabilities();
                    if (Mouse.isButtonDown(0)) {
                        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, buf);
                        Vector3f v = new Vector3f(1, 0, 0);
                    }
                }
            }
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("ExampleMultiBlock.java"),
            """
            package com.example.library;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.EnumHand;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public class ExampleMultiBlock extends Block {
                public ExampleMultiBlock(Material mat) {
                    super(mat);
                    this.hasTileEntity = false;
                }
                @Override
                public boolean onBlockActivated(World w, BlockPos pos, IBlockState state, EntityPlayer p, EnumHand hand, EnumFacing side, float hx, float hy, float hz) {
                    return hx > 0.5F && this.hasTileEntity;
                }
            }
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("ExampleLibMod.java"),
            """
            package com.example.library;
            import gnu.trove.map.hash.TIntObjectHashMap;
            import javax.vecmath.Matrix4f;
            import net.minecraft.block.Block;
            import net.minecraft.command.CommandBase;
            import net.minecraft.command.ICommandSender;
            import net.minecraft.creativetab.CreativeTabs;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.math.BlockPos;
            import net.minecraftforge.client.model.IModel;
            import net.minecraftforge.common.model.TRSRTransformation;
            import net.minecraftforge.fml.common.Loader;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.discovery.ASMDataTable;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
            import net.minecraftforge.fml.common.network.FMLEmbeddedChannel;
            import net.minecraftforge.fml.common.network.NetworkRegistry;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            import net.minecraftforge.registries.IForgeRegistry;

            @Mod(modid = "examplelib", name = "Example Lib", version = "${'$'}LIB-VER${'$'}", dependencies = "required-after:examplecore")
            public class ExampleLibMod {
                public static final String VERSION = "${'$'}LIB-VER${'$'}";
                private final TIntObjectHashMap<String> map = new TIntObjectHashMap<>();
                private Matrix4f mat = new Matrix4f();

                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent evt) {
                    ASMDataTable asm = evt.getAsmData();
                    boolean loaded = Loader.isModLoaded("other");
                    IForgeRegistry<Block> blocks = GameRegistry.findRegistry(Block.class);
                    Class<? extends TileEntity> dynTile = ConcreteExampleTile.class;
                    GameRegistry.registerTileEntity(dynTile, "examplelib:tile");
                    Block b = null;
                    b.setCreativeTab(CreativeTabs.MISC);
                    FMLEmbeddedChannel ch = NetworkRegistry.INSTANCE.newChannel("ex").values().iterator().next();
                    TRSRTransformation t = TRSRTransformation.identity();
                }

                @Mod.EventHandler
                public void serverStart(FMLServerStartingEvent evt) {
                    evt.registerServerCommand(new SubCmd());
                }

                public static class SubCmd extends CommandBase {
                    @Override public String getName() { return "excmd"; }
                    @Override public String getUsage(ICommandSender s) { return "/excmd"; }
                    @Override public void execute(MinecraftServer srv, ICommandSender s, String[] a) {}
                }
            }
            """.trimIndent()
        )

        val buildRes = Forge1122To1165GradleBuildPass(null).apply(project)
        assertTrue(buildRes.errors.isEmpty(), buildRes.errors.joinToString())
        val buildText = Files.readString(project.resolve("build.gradle"))
        assertTrue("version = '2.4.1'" in buildText, buildText)
        assertTrue("https://maven.example.org/releases" in buildText, buildText)
        assertTrue("shade 'org.example:expr-core:1.0'" in buildText, buildText)
        assertTrue("shade 'javax.vecmath:vecmath:1.5.2'" in buildText, buildText)
        assertTrue("shade 'net.sf.trove4j:trove4j:3.0.3'" in buildText, buildText)

        val bootRes = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootRes.errors.isEmpty(), bootRes.errors.joinToString())
        val modsToml = Files.readString(project.resolve("src/main/resources/META-INF/mods.toml"))
        assertFalse("examplecore" in modsToml, modsToml)
        assertTrue("version=\"2.4.1\"" in modsToml, modsToml)

        val apiRes = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("ExampleLibMod.java"))
        assertTrue("\"2.4.1\"" in modOut, modOut)
        assertTrue("ModporterLegacyAsmDataTable.current()" in modOut, modOut)
        assertTrue("ModList.get().getModFileById(\"other\") != null" in modOut, modOut)
        assertTrue("ModporterModBusRegistrations.findQueuingRegistry(Block.class)" in modOut, modOut)
        assertTrue("ModporterModBusRegistrations.queueTileEntity" in modOut, modOut)
        assertTrue("ModporterModBusRegistrations.setBlockCreativeTab" in modOut, modOut)
        assertTrue("ModporterLegacyCommands.registerServerCommand" in modOut, modOut)

        val tileOut = Files.readString(pkgDir.resolve("ConcreteExampleTile.java"))
        assertTrue("TileEntityType<ConcreteExampleTile> TYPE" in tileOut, tileOut)
        assertTrue("public void read(net.minecraft.block.BlockState state" in tileOut, tileOut)

        val regOut = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("ConcreteExampleTile::new" in regOut, regOut)
        assertTrue("computeSharedMap(\"modporter.1165.tileSuppliers\")" in regOut, regOut)
        assertTrue(Files.isRegularFile(pkgDir.resolve("ModporterLegacyAsmDataTable.java")))
        assertTrue(Files.isRegularFile(pkgDir.resolve("ModporterLegacyCommands.java")))
        assertTrue(Files.isRegularFile(pkgDir.resolve("ModporterLegacyNetworkBridge.java")))
        assertTrue("fml:outbound" in Files.readString(pkgDir.resolve("ModporterLegacyNetworkBridge.java")))
        assertTrue(Files.isRegularFile(pkgDir.resolve("ModporterLegacyModels.java")))
        assertTrue(Files.isRegularFile(pkgDir.resolve("ModporterLegacyLwjgl.java")))

        val oriOut = Files.readString(pkgDir.resolve("ExampleOrientation.java"))
        assertTrue("Direction.values()" in oriOut, oriOut)
        assertTrue("getXOffset()" in oriOut, oriOut)
        assertTrue("getString()" in oriOut, oriOut)
        assertTrue("Side.LEFT" in oriOut, oriOut)

        val glOut = Files.readString(pkgDir.resolve("ExampleGlHelper.java"))
        assertTrue("GLCapabilities" in glOut, glOut)
        assertTrue("GL11.glGetFloatv" in glOut, glOut)
        assertTrue("ModporterLegacyLwjgl.Mouse" in glOut, glOut)

        val mbOut = Files.readString(pkgDir.resolve("ExampleMultiBlock.java"))
        assertTrue("AbstractBlock.Properties modporterProps" in mbOut, mbOut)
        assertTrue("hit.getHitVec().x - pos.getX()" in mbOut, mbOut)
        assertTrue("hasTileEntity(" in mbOut, mbOut)
    }

    @Test
    fun `rewrites stage 2b itemstack fluids capabilities gui and model contracts without reflection`() {
        val project = Files.createTempDirectory(this.temp, "modporter-1122-stage2b")
        Files.createDirectories(project.resolve("src/main/resources"))
        val pkgDir = project.resolve("src/main/java/com/example/stage2b")
        Files.createDirectories(pkgDir)

        Files.writeString(
            project.resolve("build.gradle"),
            """
            archivesBaseName = 'example2b'
            minecraft {
                version = "1.12.2-14.23.5.2860"
                mappings = "snapshot_20171003"
            }
            """.trimIndent()
        )
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "example2b", "name": "Example2B", "version": "1.0.0"}]"""
        )
        Files.writeString(
            pkgDir.resolve("ExampleStage2BMod.java"),
            """
            package com.example.stage2b;
            import java.util.List;
            import net.minecraft.block.properties.IProperty;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.renderer.ItemRenderer;
            import net.minecraft.client.renderer.block.model.IBakedModel;
            import net.minecraft.client.renderer.block.model.ItemOverrideList;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.client.renderer.vertex.VertexFormat;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.model.IModelState;
            import net.minecraftforge.common.property.IUnlistedProperty;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.capability.IFluidHandler;
            import net.minecraftforge.fluids.capability.IFluidTankProperties;
            import net.minecraftforge.fml.common.Mod;

            @Mod(modid = "example2b", name = "Example2B", version = "1.0.0", dependencies = "required-after:corelib@[${'$'}LIB-VERSION${'$'},${'$'}NEXT-LIB-VERSION${'$'})")
            public class ExampleStage2BMod {
                public static final IUnlistedProperty<String> LABEL = new IUnlistedProperty<String>() {
                    @Override public String getName() { return "label"; }
                    @Override public boolean isValid(String value) { return true; }
                    @Override public Class<String> getType() { return String.class; }
                    @Override public String valueToString(String value) { return value; }
                };

                public static ItemStack roundTrip(NBTTagCompound nbt) {
                    ItemStack s = new ItemStack(nbt);
                    s.writeToNBT(nbt);
                    return s;
                }

                public static boolean checkCap(TileEntity te, Capability<?> cap) {
                    return te.hasCapability(cap, EnumFacing.UP) && te.getCapability(cap, EnumFacing.UP) != null;
                }

                public static void registerMiscEntity() {
                    net.minecraftforge.fml.common.registry.EntityRegistry.registerModEntity(
                        new net.minecraft.util.ResourceLocation("example2b", "misc"),
                        ExampleMiscEntity.class, "misc", 1, new ExampleStage2BMod(), 64, 1, false);
                }
            }

            class ExampleFluidBank implements IFluidHandler {
                @Override public int fill(FluidStack res, boolean doFill) { return 0; }
                @Override public FluidStack drain(FluidStack res, boolean doDrain) { return null; }
                @Override public FluidStack drain(int maxDrain, boolean doDrain) { return null; }
                @Override public IFluidTankProperties[] getTankProperties() { return new IFluidTankProperties[0]; }
                public IFluidTankProperties[] readOther(IFluidHandler other) { return other.getTankProperties(); }
            }

            class ExampleScreen extends GuiScreen {
                @Override
                protected void mouseClicked(int x, int y, int button) {
                    this.zLevel = 100.0F;
                    this.itemRender.zLevel = 200.0F;
                    int sum = x + y;
                    super.mouseClicked(x, y, button);
                }
            }

            class ExampleWidget {
                public void drawHoveringText(List<String> lines, int x, int y) {}
                public void renderTip(List<String> lines, int x, int y) {
                    drawHoveringText(lines, x, y);
                }
            }

            class ExampleBakedModel implements IBakedModel {
                @Override public boolean isAmbientOcclusion() { return true; }
                @Override public boolean isGui3d() { return true; }
                @Override public boolean isBuiltInRenderer() { return false; }
                @Override public TextureAtlasSprite getParticleTexture() { return null; }
                @Override public ItemOverrideList getOverrides() { return ItemOverrideList.NONE; }
                @Override public List<net.minecraft.client.renderer.block.model.BakedQuad> getQuads(IBlockState state, EnumFacing side, long rand) { return java.util.Collections.emptyList(); }
            }

            class ExampleBakedModelSub extends ExampleBakedModel {
                @Override public List<net.minecraft.client.renderer.block.model.BakedQuad> getQuads(IBlockState state, EnumFacing side, long rand) {
                    return super.getQuads(state, side, rand);
                }
            }

            abstract class ExampleSidedInv implements net.minecraft.inventory.ISidedInventory {
                @Override public String getName() { return "ex"; }
            }

            @net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder("MixedCaseMod")
            class ExampleHolders {
                @net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder("Mixed-Item")
                public static final net.minecraft.item.Item MIXED = null;
                public static net.minecraft.util.ResourceLocation dynId(String clsName) {
                    return new net.minecraft.util.ResourceLocation("Example2B", clsName);
                }
            }

            class ExampleModelTesr extends net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer<net.minecraft.tileentity.TileEntity> {
                private final String label;
                public ExampleModelTesr(String label) { this.label = label; }
            }

            class ExampleMiscEntity extends net.minecraft.entity.Entity {
                private IBlockState stateField;
                public ExampleMiscEntity(net.minecraft.world.World world) { super(world); }
                @Override protected void entityInit() {}
                @Override protected void readEntityFromNBT(NBTTagCompound c) {}
                @Override protected void writeEntityToNBT(NBTTagCompound c) {}
            }

            class ExampleUseItem extends net.minecraft.item.Item {
                @Override
                public boolean doesSneakBypassUse(ItemStack stack, net.minecraft.world.IBlockAccess world, net.minecraft.util.math.BlockPos pos, net.minecraft.entity.player.EntityPlayer player) {
                    return false;
                }

                @Override
                public net.minecraft.util.EnumActionResult onItemUse(net.minecraft.entity.player.EntityPlayer player, net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, net.minecraft.util.EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ) {
                    return super.onItemUse(player, world, pos, hand, facing, hitX, hitY, hitZ);
                }

                @Override
                public net.minecraft.util.EnumActionResult onItemUseFirst(net.minecraft.entity.player.EntityPlayer player, net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, EnumFacing side, float hitX, float hitY, float hitZ, net.minecraft.util.EnumHand hand) {
                    return super.onItemUseFirst(player, world, pos, side, hitX, hitY, hitZ, hand);
                }
            }
            """.trimIndent()
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val out = Files.readString(pkgDir.resolve("ExampleStage2BMod.java"))
        assertTrue("IUnlistedProperty<String>" in out, out)
        assertTrue("ItemStack.read(nbt)" in out, out)
        assertTrue("s.write(nbt)" in out, out)
        assertTrue("isPresent()" in out, out)
        assertTrue(".orElse(null)" in out, out)
        assertTrue("IFluidHandler.FluidAction" in out, out)
        assertTrue("ModporterLegacyFluids.getTankProperties(other)" in out, out)
        assertTrue("public int getTanks()" in out, out)
        assertTrue("public boolean mouseClicked(double pMouseX, double pMouseY, int button)" in out, out)
        assertTrue("final int x = (int) pMouseX;" in out, out)
        assertTrue("this.setBlitOffset(" in out, out)
        assertTrue("itemRenderer.zLevel = 200.0F" in out, out)
        assertTrue("drawHoveringText(lines, x, y);" in out, out)
        assertTrue("isSideLit()" in out, out)
        assertTrue("ItemOverrideList.EMPTY" in out, out)
        assertTrue("final long rand = modporterRand" in out, out)
        assertTrue("super.getQuads(state, side, new java.util.Random(rand))" in out, out)
        assertFalse("@Override\r\n    public String getName()" in out, out)
        assertFalse("@Override\n    public String getName()" in out, out)
        assertFalse("ExampleModelTesr(net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher" in out, out)
        assertTrue("ObjectHolder(\"mixedcasemod\")" in out, out)
        assertTrue("ObjectHolder(\"mixed-item\")" in out, out)
        assertTrue("ModporterLegacyResourceLocations.of(\"Example2B\", clsName)" in out, out)
        assertTrue(Files.isRegularFile(pkgDir.resolve("ModporterLegacyResourceLocations.java")))
        assertTrue("net.minecraft.block.Blocks.AIR.getDefaultState()" in out, out)
        val regOut = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("EntityClassification.MISC" in regOut, regOut)
        assertFalse("EntityClassification.CREATURE" in regOut, regOut)
        assertTrue("doesSneakBypassUse(net.minecraft.item.ItemStack stack, net.minecraft.world.IWorldReader world" in out, out)
        assertTrue("super.onItemUse(new net.minecraft.item.ItemUseContext(world, player, hand, player.getHeldItem(hand)" in out, out)
        assertTrue("public net.minecraft.util.ActionResultType onItemUseFirst(net.minecraft.item.ItemStack modporterStack, net.minecraft.item.ItemUseContext context)" in out, out)
        assertTrue("super.onItemUseFirst(player.getHeldItem(hand), new net.minecraft.item.ItemUseContext(world, player, hand, player.getHeldItem(hand)" in out, out)
        val tomlOut = Files.readString(project.resolve("src/main/resources/META-INF/mods.toml"))
        assertTrue("versionRange=\"[0,)\"" in tomlOut, tomlOut)
    }

    @Test
    fun `batch 3 to 8 dist safety, qualified SidedProxy, multi-tier TileEntity, Fluid, model wiring, and forge_marker blockstate expansion`() {
        val project = Files.createTempDirectory(this.temp, "modporter-1122-batch8")
        val pkgDir = project.resolve("src/main/java/com/example/distmod")
        val assets = project.resolve("src/main/resources/assets/distmod")
        Files.createDirectories(pkgDir)
        Files.createDirectories(assets.resolve("blockstates"))
        Files.createDirectories(assets.resolve("models/block"))
        Files.createDirectories(assets.resolve("textures/blocks"))
        Files.createDirectories(assets.resolve("textures/items"))
        Files.createDirectories(assets.resolve("recipes"))

        Files.writeString(
            project.resolve("build.gradle"),
            """
            archivesBaseName = 'distmod'
            minecraft {
                version = "1.12.2-14.23.5.2860"
                mappings = "snapshot_20171003"
            }
            """.trimIndent()
        )
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "distmod", "name": "DistMod", "version": "1.0.0"}]"""
        )

        Files.writeString(
            pkgDir.resolve("ProxyRefs.java"),
            """
            package com.example.distmod;
            public interface ProxyRefs {
                String BASE_PKG = "com.example.distmod";
                String SERVER_PROXY = BASE_PKG + ".ServerProxy";
            }
            """.trimIndent()
        )
        Files.writeString(
            pkgDir.resolve("ExampleDistMod.java"),
            """
            package com.example.distmod;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.properties.PropertyEnum;
            import net.minecraft.client.renderer.block.model.ModelResourceLocation;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.IProjectile;
            import net.minecraft.item.IItemPropertyGetter;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.BlockRenderLayer;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.IStringSerializable;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraftforge.client.event.DrawBlockHighlightEvent;
            import net.minecraftforge.client.model.ModelLoader;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fluids.FluidRegistry;
            import net.minecraftforge.fml.common.FMLCommonHandler;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.SidedProxy;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import java.util.Collections;
            import java.util.Locale;

            @Mod(modid = ExampleDistMod.MOD_ID, name = "DistMod", version = "1.0.0")
            public class ExampleDistMod {
                public static final String MOD_ID = "distmod";
                public static final String CLIENT_PROXY = "com.example.distmod.ClientProxy";

                @Mod.Instance(MOD_ID)
                public static ExampleDistMod instance;

                @SidedProxy(clientSide = ExampleDistMod.CLIENT_PROXY, serverSide = ProxyRefs.SERVER_PROXY)
                public static IExampleProxy proxy;

                public static final Fluid EXAMPLE_FLUID = new Fluid("example_juice",
                    new ResourceLocation(MOD_ID, "blocks/juice_still"),
                    new ResourceLocation(MOD_ID, "blocks/juice_flow"));

                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    FluidRegistry.registerFluid(EXAMPLE_FLUID);
                    Item gadget = new ExampleGadgetItem();
                    MinecraftForge.EVENT_BUS.register(gadget);
                    ModelLoader.setCustomModelResourceLocation(gadget, 0, new ModelResourceLocation(new ResourceLocation(MOD_ID, "gadget"), "inventory"));
                }
            }

            interface IExampleProxy {}
            class ClientProxy implements IExampleProxy {
                void registerRenders(Item item) {
                    net.minecraftforge.fml.client.registry.RenderingRegistry.registerEntityRenderingHandler(
                        ExampleSpriteEntity.class,
                        mgr -> new net.minecraft.client.renderer.entity.RenderSnowball<>(mgr, item, null)
                    );
                }
            }
            class ServerProxy implements IExampleProxy {}

            enum ExampleDir implements IStringSerializable {
                UP;
                @Override public String getName() { return name().toLowerCase(Locale.ROOT); }
            }

            class ExampleDistBlock extends Block {
                public static final PropertyEnum<ExampleDir> SINGLE_DIR = PropertyEnum.create("dir", ExampleDir.class, Collections.singletonList(ExampleDir.UP));
                public ExampleDistBlock() { super(Material.ROCK); }
                @Override public BlockRenderLayer getBlockLayer() { return BlockRenderLayer.CUTOUT; }
                public int queryLight(IBlockAccess access, net.minecraft.util.math.BlockPos pos) { return access.getCombinedLight(pos, 0); }
                public void checkHighlight(DrawBlockHighlightEvent evt) {
                    if (evt.getPlayer() != null) FMLCommonHandler.instance().showGuiScreen(null);
                }
            }

            class ExampleGadgetItem extends Item {
                public ExampleGadgetItem() {
                    setMaxDamage(32);
                    setMaxStackSize(1);
                    addPropertyOverride(new ResourceLocation("active"), new IItemPropertyGetter() {
                        @Override public float apply(ItemStack stack, World worldIn, EntityLivingBase entityIn) { return 1.0F; }
                    });
                }
                @SubscribeEvent
                public void onWorldLoad(net.minecraftforge.event.world.WorldEvent.Load evt) {}
            }

            class ExampleSpriteEntity extends Entity implements IProjectile {
                public ExampleSpriteEntity(World w) { super(w); }
                @Override protected void entityInit() {}
                @Override protected void readEntityFromNBT(NBTTagCompound c) {}
                @Override protected void writeEntityToNBT(NBTTagCompound c) {}
                @Override public void shoot(double x, double y, double z, float vel, float inacc) {}
            }

            abstract class BaseSyncTile extends TileEntity {
                protected String token;
                public BaseSyncTile() { initToken(); }
                protected void initToken() { this.token = "ok"; }
            }

            class ChildSyncTile extends BaseSyncTile {
                public ChildSyncTile() { super(); }
            }
            """.trimIndent()
        )

        Files.writeString(assets.resolve("textures/blocks/machine.png"), "")
        Files.writeString(assets.resolve("textures/items/gadget.png"), "")
        Files.writeString(assets.resolve("models/block/machine_base.json"), """
            {
              "parent": "cube_all",
              "textures": { "all": "distmod:blocks/machine" }
            }
        """.trimIndent())
        Files.writeString(assets.resolve("blockstates/machine.json"), """
            {
              "forge_marker": 1,
              "defaults": { "model": "distmod:custom_loader", "custom": { "base": "distmod:machine#base_preset" } },
              "variants": {
                // facing presets
                "base_preset": [{ "model": "distmod:machine_base" }],
                "inventory": [{ "transform": "forge:default-block" }],
                "dir": { "up": {} },
                "powered": { "true": {}, "false": { "y": 90 } }
              }
            }
        """.trimIndent())
        Files.writeString(assets.resolve("recipes/machine.json"), """
            {
              "type": "custommod:wrapper",
              "conditions": [
                { "type": "minecraft:item_exists", "item": "distmod:machine" },
                { "type": "custommod:flag_enabled" }
              ],
              "source": {
                "type": "forge:ore_shaped",
                "pattern": ["DI"],
                "key": {
                  "D": { "type": "forge:ore_dict", "ore": "dyeLightBlue" },
                  "I": { "type": "forge:ore_dict", "ore": "ingotCopper" }
                },
                "result": { "item": "distmod:machine", "count": 4, "data": 0 }
              }
            }
        """.trimIndent())

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        val bsPass = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bsPass.errors.isEmpty(), bsPass.errors.joinToString())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())
        val resPass = Forge1122To1165ResourcesAndDatapackPass(null).apply(project)
        assertTrue(resPass.errors.isEmpty(), resPass.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("ExampleDistMod.java"))
        assertTrue("DistExecutor.unsafeRunForDist" in modOut, modOut)
        assertTrue("new com.example.distmod.ClientProxy()" in modOut, modOut)
        assertTrue("new com.example.distmod.ServerProxy()" in modOut, modOut)
        assertTrue("modporterAsEventListener()" in modOut, modOut)
        assertTrue("ModporterLegacyModels.setCustomModelResourceLocation" in modOut, modOut)
        assertTrue("ModporterLegacyDistCompat.getClientPlayer()" in modOut, modOut)
        assertTrue("ModporterLegacyDistCompat.showGuiScreen(" in modOut, modOut)
        assertTrue("ModporterLegacyDistCompat.getCombinedLight(" in modOut, modOut)
        assertTrue("modporterRegisterProperty_0" in modOut, modOut)
        assertFalse("maxStackSize(1)" in modOut, modOut)
        assertTrue("ModporterLegacyBlockState.createEnumProperty" in modOut, modOut)
        assertTrue("_interface = net.minecraft.entity.IRendersAsItem.class" in modOut, modOut)
        assertFalse("EntityType<? extends BaseSyncTile>" in modOut, modOut)
        assertTrue("public ChildSyncTile(net.minecraft.tileentity.TileEntityType<?> tileEntityTypeIn)" in modOut, modOut)
        assertTrue("initToken();" in modOut, modOut)

        val fluidOut = Files.readString(pkgDir.resolve("ModporterLegacyFluids.java"))
        assertTrue("queueNativeFluid(this);" in fluidOut, fluidOut)
        assertTrue("protected boolean isEmpty()" in fluidOut, fluidOut)

        val modelsOut = Files.readString(pkgDir.resolve("ModporterLegacyModels.java"))
        assertTrue("ClientModelSubscriber" in modelsOut, modelsOut)
        assertTrue("ModelBakeEvent" in modelsOut, modelsOut)

        val regOut = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("computeSharedList(\"modporter.1165.queuedBlocks\")" in regOut, regOut)
        assertTrue("drainOwned(QUEUED_FLUIDS" in regOut, regOut)
        assertTrue("ownsNamespace(" in regOut, regOut)

        val bsOut = Files.readString(assets.resolve("blockstates/machine.json"))
        assertFalse("forge_marker" in bsOut, bsOut)
        assertFalse("base_preset" in bsOut, bsOut)
        assertFalse("dir=" in bsOut, bsOut)
        assertTrue("\"powered=true\"" in bsOut && "\"powered=false\"" in bsOut, bsOut)
        assertTrue("distmod:block/machine_base" in bsOut, bsOut)

        val itemModelOut = Files.readString(assets.resolve("models/item/machine.json"))
        assertTrue("distmod:block/machine_base" in itemModelOut, itemModelOut)

        val recipeOut = Files.readString(project.resolve("src/main/resources/data/distmod/recipes/machine.json"))
        assertTrue("forge:dyes/light_blue" in recipeOut, recipeOut)
        assertTrue("forge:ingots/copper" in recipeOut, recipeOut)
        assertTrue("\"count\": 4" in recipeOut, recipeOut)
        assertTrue("forge:item_exists" in recipeOut, recipeOut)
        assertFalse("custommod:" in recipeOut, recipeOut)
    }

    @Test
    fun `rewrites face solid shape, cannotAttach, lambda GuiConfirmOpenLink, setUnlocalizedName method refs, generic setCreativeTab, and Launch blackboard`() {
        val project = Files.createTempDirectory(this.temp, "modporter-1122-batch9-openmods")
        val pkgDir = project.resolve("src/main/java/com/example/solidmod")
        Files.createDirectories(pkgDir)
        Files.createDirectories(project.resolve("src/main/resources"))

        Files.writeString(
            project.resolve("build.gradle"),
            """
            archivesBaseName = 'solidmod'
            minecraft {
                version = "1.12.2-14.23.5.2860"
                mappings = "snapshot_20171003"
            }
            """.trimIndent()
        )
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "solidmod", "name": "SolidMod", "version": "1.0.0"}]"""
        )
        Files.writeString(
            pkgDir.resolve("SolidHelper.java"),
            """
            package com.example.solidmod;
            import net.minecraft.block.Block;
            import net.minecraft.block.state.BlockFaceShape;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiConfirmOpenLink;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.OpenGlHelper;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.client.renderer.vertex.VertexBuffer;
            import net.minecraft.creativetab.CreativeTabs;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.launchwrapper.Launch;
            import net.minecraft.server.management.PlayerChunkMapEntry;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IBlockAccess;
            import net.minecraftforge.common.model.IModelState;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.FluidUtil;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.network.FMLOutboundHandler;
            import net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder;
            import java.util.Optional;
            import java.util.function.BiConsumer;
            import java.util.function.Consumer;

            @Mod(modid = "solidmod", name = "SolidMod", version = "1.0.0")
            public class SolidHelper {
                @ObjectHolder("minecraft:bucket")
                private static final Item HELD_BUCKET = null;
                public static boolean checkFace(IBlockAccess world, BlockPos pos, EnumFacing side) {
                    IBlockState state = world.getBlockState(pos);
                    return Block.isExceptionBlockForAttaching(state.getBlock()) ||
                        state.getBlockFaceShape(world, pos, side.getOpposite()) == BlockFaceShape.SOLID;
                }

                public static <T> void visit(T target, BiConsumer<T, CreativeTabs> fn, CreativeTabs tab) {
                    fn.accept(target, tab);
                }

                public static void configure(Item item, Block block, CreativeTabs tab, Consumer<String> sink) {
                    sink.accept("init");
                    Consumer<String> a = item::setUnlocalizedName;
                    Consumer<String> b = block::setTranslationKey;
                    visit(item, (entry, t) -> entry.setCreativeTab(t), tab);
                }

                public static void promptLink() {
                    Minecraft.getMinecraft().displayGuiScreen(new GuiConfirmOpenLink((response, id) -> {
                        if (response) sinkLog(id);
                    }, "https://example.com", 0, false));
                }

                public static boolean isDeobf() {
                    return Boolean.TRUE.equals(Launch.blackboard.get("fml.deobfuscatedEnvironment"));
                }

                public static FluidStack fluidIn(ItemStack stack) {
                    return FluidUtil.getFluidContained(stack);
                }

                public static void renderAndNet(BufferBuilder buf, VertexBuffer vb, PlayerChunkMapEntry entry) {
                    int mode = buf.getDrawMode();
                    vb.bufferData(buf.getByteBuffer());
                    vb.drawArrays(mode);
                    vb.deleteGlBuffers();
                    GlStateManager.resetColor();
                    OpenGlHelper.setClientActiveTexture(OpenGlHelper.defaultTexUnit);
                    OpenGlHelper.glBindBuffer(OpenGlHelper.GL_ARRAY_BUFFER, 0);
                    IModelState ms = part -> Optional.empty();
                    Object target = FMLOutboundHandler.OutboundTarget.TRACKING_ENTITY;
                    int players = entry.getWatchingPlayers().size();
                }

                private static void sinkLog(int id) {}

                static class ExampleSprite extends TextureAtlasSprite {
                    protected ExampleSprite(TextureAtlasSprite parent) {
                        super("solidmod:example");
                        this.originX = parent.getOriginX();
                        this.minU = parent.getMinU();
                    }
                    @Override public int[][] getFrameTextureData(int index) {
                        setFramesTextureData(java.util.Collections.emptyList());
                        return super.getFrameTextureData(index);
                    }
                }
            }
            """.trimIndent()
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(pkgDir.resolve("SolidHelper.java"))
        assertTrue("ModporterLegacyWorldCompat.cannotAttach(" in out, out)
        assertTrue("state.isSolidSide(" in out, out)
        assertFalse("BlockVoxelShape.SOLID" in out, out)
        assertTrue("noopTranslationKey(item, modporterKey)" in out, out)
        assertTrue("noopTranslationKey(block, modporterKey)" in out, out)
        assertTrue("ModporterModBusRegistrations.setCreativeTab(entry, t)" in out, out)
        assertTrue("new net.minecraft.client.gui.screen.ConfirmOpenLinkScreen((response) -> {" in out, out)
        assertTrue("final int id = 0;" in out, out)
        assertFalse("private static final Item HELD_BUCKET" in out, out)
        assertTrue("private static Item HELD_BUCKET" in out, out)
        assertTrue(".filter(modporterFluid -> !modporterFluid.isEmpty()).orElse(null)" in out, out)
        assertTrue("ModporterLegacyModels.getDrawMode(buf)" in out, out)
        assertTrue("clearCurrentColor()" in out, out)
        assertTrue("GlStateManager.clientActiveTexture(" in out, out)
        assertTrue("GL15.glBindBuffer(" in out, out)

        val regOut = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("public static <T extends Block> T setCreativeTab(" in regOut, regOut)
        assertTrue("public static <T extends Item> T setCreativeTab(" in regOut, regOut)
        assertTrue("public static <T> T noopTranslationKey(" in regOut, regOut)

        val stubOut = Files.readString(pkgDir.resolve("ModporterLegacyCoremodStubs.java"))
        assertTrue("fml.deobfuscatedEnvironment" in stubOut, stubOut)

        val modelsOut = Files.readString(pkgDir.resolve("ModporterLegacyModels.java"))
        assertFalse("default Optional<TRSRTransformation> apply(Optional<? extends IModelPart> part)" in modelsOut, modelsOut)
        assertTrue("public void setFramesTextureData(" in modelsOut, modelsOut)
        assertTrue("public int[][] getFrameTextureData(int frame)" in modelsOut, modelsOut)
        assertTrue("return super.getFrameTextureData(index);" in out, out)
        assertTrue("this.originX = 0;" in out, out)

        val netOut = Files.readString(pkgDir.resolve("ModporterLegacyNetworkBridge.java"))
        assertTrue("TRACKING_POINT" in netOut && "TRACKING_ENTITY" in netOut, netOut)
        assertTrue("dimensionKey(point.dimension)" in netOut)
        assertTrue("sp.world.getDimensionKey() == destination" in netOut)
        assertTrue("player.world.getDimensionKey() == destination" in netOut)
        assertFalse("sendToDimension(FMLProxyPacket pkt, int dimensionId) { sendToAll(pkt)" in netOut)
        assertTrue("Unmapped legacy packet dimension ID" in netOut)

        val worldOut = Files.readString(pkgDir.resolve("ModporterLegacyWorldCompat.java"))
        assertTrue("getWatchingPlayers()" in worldOut, worldOut)

        val lwjglOut = Files.readString(pkgDir.resolve("ModporterLegacyLwjgl.java"))
        assertTrue("public static class VertexBuffer" in lwjglOut, lwjglOut)

        // OpenBlocks 1.8.1 generic patterns using neutral example.* classes
        val extraProject = Files.createTempDirectory(this.temp, "modporter-openblocks-patterns-")
        val extraPkgDir = extraProject.resolve("src/main/java/com/example/extra")
        Files.createDirectories(extraPkgDir)
        Files.createDirectories(extraProject.resolve("src/main/resources"))
        Files.writeString(
            extraProject.resolve("build.gradle"),
            """
            buildscript { repositories { jcenter() } dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = '1.0.0'
            group = 'com.example.extra'
            archivesBaseName = 'extramod'
            minecraft { version = '1.12.2-14.23.5.2847'; mappings = 'snapshot_20171003' }
            """.trimIndent(),
        )
        Files.writeString(
            extraProject.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"extramod","name":"Extra Mod","version":"1.0.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            extraPkgDir.resolve("ExampleHangingAndRender.java"),
            """
            package com.example.extra;

            import java.util.function.Supplier;
            import net.minecraft.block.state.BlockFaceShape;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.ItemRenderer;
            import net.minecraft.client.renderer.RenderItem;
            import net.minecraft.client.renderer.block.model.IBakedModel;
            import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
            import net.minecraft.client.renderer.block.model.ItemOverrideList;
            import net.minecraft.client.renderer.entity.Render;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.client.renderer.texture.ITextureObject;
            import net.minecraft.client.renderer.texture.TextureUtil;
            import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
            import net.minecraft.creativetab.CreativeTabs;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityHanging;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.inventory.IContainerListener;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraftforge.client.model.SimpleModelFontRenderer;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fluids.FluidRegistry;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fml.client.FMLClientHandler;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.entity.player.EntityItemPickupEvent;
            import net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import org.apache.commons.lang3.ArrayUtils;

            public class ExampleHangingAndRender {
                public static class ExampleProvider {
                    public void setCreativeTab(Supplier<CreativeTabs> factory) {}
                }

                public static class ExampleHanging extends EntityHanging {
                    public ExampleHanging(World world) { super(world); }
                    public ExampleHanging(World world, BlockPos pos) { super(world, pos); }
                    @Override public int getWidthPixels() { return 8; }
                    @Override public int getHeightPixels() { return 8; }
                    @Override public void onBroken(Entity brokenEntity) {}
                    @Override public void playPlaceSound() {}
                }

                public static class ExampleRenderer extends Render<ExampleHanging> {
                    private final RenderItem itemRenderer;
                    protected ExampleRenderer(RenderManager rm, RenderItem itemRenderer) {
                        super(rm);
                        this.itemRenderer = itemRenderer;
                    }
                    @Override public void doRender(ExampleHanging entity, double x, double y, double z, float yaw, float pt) {
                        if (this.renderOutlines) {
                            GlStateManager.enableColorMaterial();
                        }
                        this.itemRenderer.renderItem(ItemStack.EMPTY, ItemCameraTransforms.TransformType.FIXED);
                        GlStateManager.doPolygonOffset(-3.0F, -3.0F);
                    }
                    @Override protected ResourceLocation getEntityTexture(ExampleHanging entity) { return null; }
                }

                public static class ExampleContainerSub extends ExampleContainerBase {
                    public void broadcast(int ticks) {
                        for (IContainerListener listener : listeners) listener.sendWindowProperty(null, 0, ticks);
                    }
                }
                public static class ExampleContainerBase {}

                public static BlockFaceShape shapeOf(IBlockState state, World world, BlockPos pos, EnumFacing face, ExampleProvider p, CreativeTabs tab) {
                    p.setCreativeTab(() -> tab);
                    return state.getBlockFaceShape(world, pos, face) == BlockFaceShape.MIDDLE_POLE_THICK ? BlockFaceShape.UNDEFINED : state.getBlockFaceShape(world, pos, face);
                }

                public static IBakedModel overrideOf(ItemOverrideList overrides, IBakedModel m, ItemStack s, World w, EntityLivingBase e) {
                    return overrides.handleItemState(m, s, w, e);
                }

                public static void clientExtras(ITextureObject tex, Fluid fluid, FluidStack fs, Item item, CreativeTabs tab, TileEntity te, IBlockState state, World w, BlockPos pos) {
                    FluidRegistry.addBucketForFluid(fluid);
                    FluidRegistry.getDefaultFluidName(fluid);
                    int fc = fluid.getColor(fs);
                    boolean opti = FMLClientHandler.instance().hasOptifine();
                    boolean hasTab = ArrayUtils.contains(item.getCreativeTabs(), tab);
                    ResourceLocation teKey = TileEntity.getKey(te.getClass());
                    if (state.isOpaqueCube()) state.neighborChanged(w, pos, state.getBlock(), pos);
                    int[][] mip = TextureUtil.generateMipmapData(2, 16, new int[1][256]);
                    SimpleModelFontRenderer font = new SimpleModelFontRenderer(Minecraft.getMinecraft().gameSettings, null, Minecraft.getMinecraft().getTextureManager(), false, new Object(), DefaultVertexFormats.ITEM) {};
                    font.getStringWidth("abc");
                    java.util.function.Consumer<NBTTagCompound> nbtWriter = tag -> {
                        tag.setTag("k", new NBTTagCompound());
                    };
                }

                public static class ExampleLambdaItem extends Item {
                    public ExampleLambdaItem() {
                        addPropertyOverride(new ResourceLocation("mode"), (ItemStack s, World worldIn, EntityLivingBase ent) -> 1.0F);
                        addPropertyOverride(new ResourceLocation("speed"), (s, w, ent) -> ent == null ? 0.0F : (float) ent.motionX);
                    }
                    @Override public void getSubItems(CreativeTabs tab, net.minecraft.util.NonNullList<ItemStack> items) {
                        super.getSubItems(tab, items);
                    }
                    @SubscribeEvent public void onPickup(EntityItemPickupEvent evt) {}
                }
                public static Item exampleItemHolder = new ExampleLambdaItem();
                public static void registerHeldItemBus() {
                    MinecraftForge.EVENT_BUS.register(exampleItemHolder);
                }
                @SubscribeEvent public void onSleepCheck(SleepingLocationCheckEvent evt) {
                    if (evt.getEntityPlayer() != null) evt.setResult(net.minecraftforge.fml.common.eventhandler.Event.Result.ALLOW);
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165GradleBuildPass(null).apply(extraProject).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(extraProject).errors.isEmpty())
        val extraApiPass = Forge1122To1165TypedApiPass(null).apply(extraProject)
        assertTrue(extraApiPass.errors.isEmpty(), extraApiPass.errors.joinToString())

        val extraOut = Files.readString(extraProject.resolve("src/main/java/com/example/extra/ExampleHangingAndRender.java"))
        assertTrue("extends HangingEntity" in extraOut, extraOut)
        assertTrue("public ExampleHanging(net.minecraft.entity.EntityType<? extends ExampleHanging> type, World world, BlockPos pos)" in extraOut, extraOut)
        assertTrue("super(TYPE, world, pos);" in extraOut, extraOut)
        assertFalse("this.renderOutlines" in extraOut, extraOut)
        assertTrue("this.itemRenderer.renderItem(ItemStack.EMPTY, ItemCameraTransforms.TransformType.FIXED, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY" in extraOut, extraOut)
        assertTrue("RenderSystem.polygonOffset(-3.0F, -3.0F);" in extraOut, extraOut)
        assertFalse("ModporterModBusRegistrations.setCreativeTab(p" in extraOut, extraOut)
        assertTrue("BlockVoxelShape.CENTER" in extraOut && "BlockVoxelShape.RIGID" in extraOut, extraOut)
        assertTrue("state.isSolidSide(world, pos, face)" in extraOut, extraOut)
        assertTrue("ModporterLegacyModels.handleItemState(overrides" in extraOut, extraOut)
        assertTrue("ModporterLegacyModels.generateMipmapData(" in extraOut, extraOut)
        assertTrue("ModporterLegacyFluids.FluidRegistry.addBucketForFluid(" in extraOut, extraOut)
        assertTrue("ModporterLegacyFluids.FluidRegistry.getDefaultFluidName(" in extraOut, extraOut)
        assertTrue("fluid.getAttributes().getColor(fs)" in extraOut, extraOut)
        assertTrue("ModList.get().getModFileById(\"optifine\") != null" in extraOut, extraOut)
        assertTrue("(item.getCreativeTabs()).contains(tab)" in extraOut, extraOut)
        assertTrue("(te).getType().getRegistryName()" in extraOut, extraOut)
        assertTrue("state.isSolid()" in extraOut, extraOut)
        assertTrue("state.neighborChanged(w, pos, state.getBlock(), pos, false)" in extraOut, extraOut)
        assertTrue("tag.put(\"k\"," in extraOut, extraOut)
        assertTrue("ItemModelsProperties.registerProperty(this," in extraOut, extraOut)
        assertTrue("super.fillItemGroup(tab, items);" in extraOut, extraOut)
        assertTrue("ent.getMotion().x" in extraOut, extraOut)
        assertTrue("modporterUnwrapEventListener(exampleItemHolder)" in extraOut, extraOut)
        assertTrue("if (modporterTarget instanceof com.example.extra.ExampleHangingAndRender.ExampleLambdaItem)" in extraOut, extraOut)
        assertTrue("if (!(evt.getEntityLiving() instanceof net.minecraft.entity.player.PlayerEntity))" in extraOut, extraOut)
        assertTrue("Texture tex" in extraOut, extraOut)
        assertTrue("ModporterLegacyModels.SimpleModelFontRenderer" in extraOut, extraOut)

        val extraAt = Files.readString(extraProject.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_75149_d # listeners" in extraAt, extraAt)
    }

    @Test
    fun `supports pure-library bootstrap, multiline escaped replace, shadow relocations, mixins, and flattened block enums`() {
        val libProject = temp.resolve("example-lib")
        val libPkg = libProject.resolve("src/main/java/com/example/sharedlib/util")
        Files.createDirectories(libPkg)
        Files.writeString(
            libProject.resolve("build.gradle"),
            """
            apply plugin: 'net.minecraftforge.gradle.forge'
            group = "com.example"
            archivesBaseName = "SharedLib"
            version = "0.3.3"
            """.trimIndent(),
        )
        Files.writeString(
            libPkg.resolve("ExampleHelper.java"),
            """
            package com.example.sharedlib.util;
            public class ExampleHelper {
                public static String ping() { return "ok"; }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(libProject).errors.isEmpty())
        val libToml = Files.readString(libProject.resolve("src/main/resources/META-INF/mods.toml"))
        assertTrue("modId=\"sharedlib\"" in libToml, libToml)
        val libBootstrap = libProject.resolve("src/main/java/com/example/sharedlib/util/modporter_bootstrap/ModporterLibraryBootstrap.java")
        assertTrue(Files.isRegularFile(libBootstrap))
        assertTrue("@Mod(\"sharedlib\")" in Files.readString(libBootstrap))

        val mixProject = temp.resolve("example-mixin-mod")
        val mixPkg = mixProject.resolve("src/main/java/com/example/mixinmod")
        Files.createDirectories(mixPkg)
        Files.createDirectories(mixProject.resolve("src/main/resources"))
        Files.writeString(
            mixProject.resolve("gradle.properties"),
            "modGroup=com.example\nmodVersion=6\nmodBaseName=examplemixin\nconcreteVer=0.3.3-SNAPSHOT\n",
        )
        Files.writeString(
            mixProject.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"examplemixin","name":"Example Mixin","version":"${'$'}{version}","authors":["ExampleAuthor"]}]""",
        )
        Files.writeString(
            mixProject.resolve("src/main/resources/mixins.examplemixin.json"),
            """{"required":true,"package":"com.example.mixinmod.mixin","refmap":"examplemixin.mixin.refmap.json","mixins":["MixinExampleBlock"]}""",
        )
        Files.writeString(
            mixProject.resolve("build.gradle"),
            """
            repositories {
                maven { url = 'http://repo.spongepowered.org/maven' }
                maven { url = 'http://repo.example.com/' }
            }
            group = modGroup
            archivesBaseName = modBaseName
            version = 'main-' + modVersion
            minecraft {
                def replacementVersion = 'MOD_VERSION = \"' + project.version + '\"'
                replace("MOD_VERSION = \"@EXAMPLEVER@\"",
                        replacementVersion)
            }
            dependencies {
                compile 'org.spongepowered:mixin:0.8'
                compile 'com.example.shared:sharedlib-all:' + project.concreteVer
                shadow 'com.example.shared:sharedlib-all:' + project.concreteVer
            }
            shadowJar {
                relocate 'com.example.shared', "com.example.mixinmod.repackage.com.example.shared"
            }
            """.trimIndent(),
        )
        Files.writeString(
            mixPkg.resolve("ExampleMixinMod.java"),
            """
            package com.example.mixinmod;
            import net.minecraft.block.BlockLever;
            import net.minecraft.block.BlockLog;
            import net.minecraft.block.BlockSkull;
            import net.minecraft.block.state.IBlockState;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.asm.transformers.AccessTransformer;
            @Mod(modid = "examplemixin", version = ExampleMixinMod.MOD_VERSION)
            public class ExampleMixinMod {
                public static final String MOD_VERSION = "@EXAMPLEVER@";
                public static void check(Object v, IBlockState state) {
                    if (v instanceof BlockLog.EnumAxis) {
                        BlockLog.EnumAxis a = BlockLog.EnumAxis.X;
                    } else if (v instanceof BlockLever.EnumOrientation) {
                        BlockLever.EnumOrientation o = BlockLever.EnumOrientation.DOWN_X;
                        o.getFacing();
                    }
                    Class<?> skull = BlockSkull.class;
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165GradleBuildPass(null).apply(mixProject).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(mixProject).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(mixProject)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val mixBuild = Files.readString(mixProject.resolve("build.gradle"))
        assertTrue("group = 'com.example'" in mixBuild, mixBuild)
        assertTrue("archivesName = 'examplemixin'" in mixBuild, mixBuild)
        assertTrue("arg \"-mixin.config=mixins.examplemixin.json\"" in mixBuild, mixBuild)
        assertTrue("'MixinConfigs': 'mixins.examplemixin.json'" in mixBuild, mixBuild)
        assertTrue("__MP_SENT_0_S__" in mixBuild, mixBuild)
        assertFalse("org.spongepowered:mixin" in mixBuild, mixBuild)
        assertFalse("repo.spongepowered.org" in mixBuild, mixBuild)
        assertTrue("com.example.shared:sharedlib-all:0.3.3-SNAPSHOT" in mixBuild, mixBuild)
        assertTrue(Files.isRegularFile(mixProject.resolve("src/main/resources/examplemixin.mixin.refmap.json")))

        val mixToml = Files.readString(mixProject.resolve("src/main/resources/META-INF/mods.toml"))
        assertTrue("authors=\"ExampleAuthor\"" in mixToml, mixToml)

        val mixOut = Files.readString(mixPkg.resolve("ExampleMixinMod.java"))
        assertTrue("MOD_VERSION = \"6\"" in mixOut, mixOut)
        assertTrue("ModporterLegacyBlockEnums.BlockLogEnumAxis" in mixOut, mixOut)
        assertTrue("ModporterLegacyBlockEnums.BlockLeverEnumOrientation" in mixOut, mixOut)
        assertTrue("SkullBlock.class" in mixOut, mixOut)
        assertTrue(Files.isRegularFile(mixPkg.resolve("ModporterLegacyBlockEnums.java")))
    }

    @Test
    fun `supports event-driven net, toast, resource pack, fluid tank, method refs, and null-safe handle factories`() {
        val proj = temp.resolve("example-lib2")
        val pkgDir = proj.resolve("src/main/java/com/example/netlib")
        Files.createDirectories(pkgDir)
        Files.writeString(
            proj.resolve("build.gradle"),
            """
            apply plugin: 'net.minecraftforge.gradle.forge'
            group = "com.example"
            archivesBaseName = "netlib"
            version = "1.0.0"
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ExampleAccessor.java"),
            """
            package com.example.netlib;
            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            public interface ExampleAccessor<T> {
                T get(Object owner);
                void set(Object owner, T value);
                interface ExampleInvoker {
                    Object invoke(Object owner, Object... args);
                }
                static <T> ExampleAccessor<T> from(Field f) {
                    return new ExampleAccessor<T>() {
                        public T get(Object owner) { return null; }
                        public void set(Object owner, T value) {}
                    };
                }
                static ExampleInvoker fromMethod(Method m) {
                    return (o, a) -> null;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ExampleLibFeatures.java"),
            """
            package com.example.netlib;
            import java.io.File;
            import java.io.IOException;
            import java.io.InputStream;
            import java.util.Optional;
            import java.util.Random;
            import java.util.Set;
            import java.util.function.BiConsumer;
            import java.util.function.Predicate;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.gui.ScaledResolution;
            import net.minecraft.client.gui.toasts.GuiToast;
            import net.minecraft.client.gui.toasts.IToast;
            import net.minecraft.client.resources.AbstractResourcePack;
            import net.minecraft.creativetab.CreativeTabs;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.crafting.FurnaceRecipes;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.tileentity.TileEntityFurnace;
            import net.minecraft.util.math.MathHelper;
            import net.minecraft.world.WorldServer;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.FluidTank;
            import net.minecraftforge.fluids.FluidTankInfo;
            import net.minecraftforge.fluids.IFluidTank;
            import net.minecraftforge.fml.common.Loader;
            import net.minecraftforge.fml.common.network.ByteBufUtils;
            import net.minecraftforge.fml.common.network.FMLEventChannel;
            import net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientCustomPacketEvent;
            import net.minecraftforge.fml.common.network.NetworkRegistry;
            import net.minecraftforge.fml.relauncher.Side;
            public class ExampleLibFeatures extends AbstractResourcePack implements IToast, IFluidTank {
                public ExampleLibFeatures(File f) { super(f); }
                public static final Predicate<ItemStack> FUEL = TileEntityFurnace::isItemFuel;
                public void wire(Block blk, Optional<CreativeTabs> tab, WorldServer ws, Side side, Chunk chunk) {
                    tab.ifPresent(blk::setCreativeTab);
                    FMLEventChannel ch = NetworkRegistry.INSTANCE.newEventDrivenChannel("ExampleChan");
                    BiConsumer<io.netty.buffer.ByteBuf, NBTTagCompound> w = ByteBufUtils::writeTag;
                    int r = MathHelper.getInt(new Random(), 1, 5);
                    String name = Loader.instance().activeModContainer().getName();
                    ItemStack smelt = FurnaceRecipes.instance().getSmeltingResult(ItemStack.EMPTY);
                    if (side.isServer()) { ws.deferTask(() -> {}); }
                    int cx = chunk.x;
                    int cz = chunk.z;
                    ws.getPlayers(EntityPlayerMP.class, p -> true);
                }
                @Override public Visibility draw(GuiToast toastGui, long delta) { return Visibility.HIDE; }
                @Override protected InputStream getInputStreamByName(String name) throws IOException { return null; }
                @Override protected boolean hasResourceName(String name) { return false; }
                @Override public Set<String> getResourceDomains() { return java.util.Collections.emptySet(); }
                @Override public FluidStack getFluid() { return FluidStack.EMPTY; }
                @Override public int getFluidAmount() { return 0; }
                @Override public int getCapacity() { return 1000; }
                @Override public FluidTankInfo getInfo() { return null; }
                @Override public int fill(FluidStack resource, boolean doFill) { return 0; }
                @Override public FluidStack drain(int maxDrain, boolean doDrain) { return FluidStack.EMPTY; }
                public static class TankSub extends FluidTank {
                    public TankSub(FluidStack fs, int cap) { super(fs, cap); }
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165GradleBuildPass(null).apply(proj).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val res = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())

        val outFeat = Files.readString(pkgDir.resolve("ExampleLibFeatures.java"))
        assertTrue("AbstractFurnaceTileEntity::isFuel" in outFeat, outFeat)
        assertTrue("ModporterModBusRegistrations.setCreativeTab(blk, modporterTab)" in outFeat, outFeat)
        assertTrue("ModporterLegacyNetworkBridge.FMLEventChannel" in outFeat, outFeat)
        assertTrue("ModporterLegacyNetworkBridge.ByteBufUtils::writeTag" in outFeat, outFeat)
        assertTrue("MathHelper.nextInt(" in outFeat, outFeat)
        assertTrue("getModInfo().getDisplayName()" in outFeat, outFeat)
        assertTrue("ModporterLegacyWorldCompat.getSmeltingResult(" in outFeat, outFeat)
        assertTrue("side.isDedicatedServer()" in outFeat, outFeat)
        assertTrue("chunk.getPos().x" in outFeat, outFeat)
        assertTrue("func_230444_a_(com.mojang.blaze3d.matrix.MatrixStack matrixStack, net.minecraft.client.gui.toasts.ToastGui toastGui, long delta)" in outFeat, outFeat)
        assertTrue("getInputStream(String name)" in outFeat, outFeat)
        assertTrue("resourceExists(String name)" in outFeat, outFeat)
        assertTrue("getResourceNamespaces(net.minecraft.resources.ResourcePackType modporterPackType)" in outFeat, outFeat)
        assertTrue("if (fs != null)" in outFeat && "this.setFluid(fs);" in outFeat, outFeat)
        assertTrue("isFluidValid(net.minecraftforge.fluids.FluidStack stack)" in outFeat, outFeat)

        val outAcc = Files.readString(pkgDir.resolve("ExampleAccessor.java"))
        assertTrue("if (f == null)" in outAcc && "new ExampleAccessor<T>()" in outAcc, outAcc)
        assertTrue("if (m == null)" in outAcc && "new ExampleInvoker()" in outAcc, outAcc)

        val netBridge = Files.readString(pkgDir.resolve("modporter_bootstrap/ModporterLegacyNetworkBridge.java"))
        assertTrue("public FMLEventChannel newEventDrivenChannel(" in netBridge, netBridge)
        assertTrue("toS3FPackets() throws java.io.IOException" in netBridge, netBridge)
        val atCfg = Files.readString(proj.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_77701_a" in atCfg, atCfg)
    }

    @Test
    fun `migrates legacy delegate worlds chunks mixins gl pointers entity capabilities and flattened blocks`(@TempDir tempDir: Path) {
        val proj = tempDir.resolve("example_ship")
        Files.writeString(
            proj.resolve("gradle.properties").also { Files.createDirectories(it.parent) },
            "mod_version=1.0.0\nmod_id=exampleship\nmod_group=com.example.ship\n",
        )
        Files.writeString(
            proj.resolve("build.gradle"),
            "archivesBaseName = 'ExampleShip'\n",
        )
        val pkgDir = proj.resolve("src/main/java/com/example/ship")
        Files.createDirectories(pkgDir)

        Files.writeString(
            pkgDir.resolve("ExampleDelegateWorld.java"),
            """
            package com.example.ship;
            import net.minecraft.block.Block;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.init.Blocks;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.EnumSkyBlock;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
            public class ExampleDelegateWorld extends World {
                private ExampleDelegateWorld(World parent, boolean remote) {
                    super(parent.getSaveHandler(), parent.getWorldInfo(), parent.provider, parent.profiler, remote);
                }
                public void sample(ExtendedBlockStorage storage, BlockPos pos, IBlockState state) {
                    int lv = EnumSkyBlock.SKY.defaultLightValue;
                    Block b = Blocks.WATERLILY;
                    TileEntity te = state.getBlock().createTileEntity(this, state);
                    for (Object p : state.getProperties().keySet()) {}
                }
            }
            class ExampleDelegateChunk extends Chunk {
                public ExampleDelegateChunk(World world, int cx, int cz) { super(world, cx, cz); }
            }
            """.trimIndent(),
        )

        Files.writeString(
            pkgDir.resolve("ExampleVesselEntity.java"),
            """
            package com.example.ship;
            import net.minecraft.client.renderer.GLAllocation;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            public abstract class ExampleVesselEntity extends Entity {
                public double prevPosX, prevPosY, prevPosZ, velX, velY, velZ;
                public ExampleVesselEntity(World worldIn) { super(worldIn); }
                public abstract String getCapabilities();
                public void syncState(double x, double y, double z, Entity other) {
                    this.prevPosX = this.posX = x;
                    velX = motionX = x;
                    width = 2.0F;
                    height = 3.0F;
                    other.onGround = false;
                    boolean hit = other.collided;
                    other.collided = hit;
                    int dl = GLAllocation.generateDisplayLists(1);
                    GlStateManager.glVertexPointer(3, 5126, 28, 0);
                }
            }
            """.trimIndent(),
        )

        Files.writeString(
            pkgDir.resolve("ExampleCoreMixin.java"),
            """
            package com.example.ship;
            import net.minecraft.block.properties.IProperty;
            import net.minecraft.block.properties.PropertyEnum;
            import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;
            import org.spongepowered.asm.mixin.Mixin;
            @IFMLLoadingPlugin.Name("ExampleCore")
            @Mixin(PropertyEnum.class)
            public class ExampleCoreMixin {
                public IProperty<?> asProp() { return (IProperty) this; }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val res = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())

        val outWorld = Files.readString(pkgDir.resolve("ExampleDelegateWorld.java"))
        assertTrue("ModporterLegacyWorldCompat.LegacyDelegateWorld" in outWorld, outWorld)
        assertTrue("super(parent, remote)" in outWorld, outWorld)
        assertTrue("ModporterLegacyWorldCompat.LegacyDelegateChunk" in outWorld, outWorld)
        assertTrue("LightType.SKY.defaultLightValue" in outWorld, outWorld)
        assertTrue("Blocks.LILY_PAD" in outWorld, outWorld)
        assertTrue("createTileEntity(state, this)" in outWorld, outWorld)
        assertTrue("state.getProperties())" in outWorld, outWorld)

        val outEntity = Files.readString(pkgDir.resolve("ExampleVesselEntity.java"))
        assertTrue("getLegacyCapabilities()" in outEntity, outEntity)
        assertTrue("ModporterLegacyWorldCompat.setEntityPosX(this, x)" in outEntity, outEntity)
        assertTrue("ModporterLegacyWorldCompat.setEntityMotionX(this, x)" in outEntity, outEntity)
        assertTrue("this.modporterSetWidth(" in outEntity, outEntity)
        assertTrue("other.setOnGround(false)" in outEntity, outEntity)
        assertTrue("other.collidedHorizontally || other.collidedVertically" in outEntity, outEntity)
        assertTrue("org.lwjgl.opengl.GL11.glGenLists(1)" in outEntity, outEntity)
        assertTrue("org.lwjgl.opengl.GL11.glVertexPointer(3, 5126, 28, (long) (0))" in outEntity, outEntity)

        val outMixin = Files.readString(pkgDir.resolve("ExampleCoreMixin.java"))
        assertTrue("@ModporterLegacyCoremodStubs.IFMLLoadingPlugin.Name(" in outMixin, outMixin)
        assertTrue("(Property) (Object) this" in outMixin, outMixin)

        val worldCompat = Files.readString(pkgDir.resolve("modporter_bootstrap/ModporterLegacyWorldCompat.java"))
        assertTrue("public static class ExtendedBlockStorage" in worldCompat, worldCompat)
        assertTrue("public static abstract class LegacyDelegateWorld extends World" in worldCompat, worldCompat)
        assertTrue("public static class LegacyDelegateChunk extends net.minecraft.world.chunk.Chunk" in worldCompat, worldCompat)
    }

    @Test
    fun `rewrites bed blocks gui buttons command coordinates tile packets and item stack AT without reflection`(@TempDir tempDir: Path) {
        val proj = tempDir.resolve("example-vessel-mod")
        val pkgDir = proj.resolve("src/main/java/com/example/vessel")
        Files.createDirectories(pkgDir)
        Files.writeString(
            proj.resolve("gradle.properties"),
            "mod_version=1.0.0\nmod_id=examplevessel\nmod_group=com.example.vessel\n",
        )
        Files.writeString(
            proj.resolve("build.gradle"),
            "version = '1.0'\ngroup = 'com.example.vessel'\narchivesBaseName = 'examplevessel'\n",
        )
        Files.writeString(
            proj.resolve("src/main/resources/mcmod.info").also { Files.createDirectories(it.parent) },
            """[{"modid":"examplevessel","name":"Example Vessel","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            pkgDir.resolve("ExampleBedBlock.java"),
            """
            package com.example.vessel;
            import net.minecraft.block.BlockBed;
            import net.minecraft.block.SoundType;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.init.Blocks;
            import net.minecraft.item.Item;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public class ExampleBedBlock extends BlockBed {
                public ExampleBedBlock() {
                    super();
                    this.setSoundType(SoundType.CLOTH);
                    disableStats();
                }
                public void checkBed(World worldIn, BlockPos pos, EntityPlayer player, Item item) {
                    IBlockState state = worldIn.getBlockState(pos);
                    if (state.getValue(PART) == BlockBed.EnumPartType.HEAD) {
                        BlockPos next = pos.offset(state.getValue(FACING));
                        if (worldIn.provider.canRespawnHere() && player.bedLocation.equals(next)) {
                            player.bedLocation = null;
                            player.bedLocation = pos;
                        } else {
                            worldIn.newExplosion(null, pos.getX(), pos.getY(), pos.getZ(), 5.0F, true, true);
                        }
                    }
                    Blocks.FIRE.setFireInfo(this, 5, 20);
                    item.setMaxStackSize(1);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ExampleScreen.java"),
            """
            package com.example.vessel;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.inventory.GuiContainer;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.inventory.Container;
            import net.minecraft.entity.player.EntityPlayer;
            public class ExampleScreen extends GuiContainer {
                public static class SampleContainer extends Container {
                    public SampleContainer() { super(); }
                    @Override public boolean canInteractWith(EntityPlayer player) { return true; }
                }
                private GuiButton actionBtn;
                public ExampleScreen() { super(new SampleContainer()); }
                @Override
                public void initGui() {
                    super.initGui();
                    buttonList.clear();
                    actionBtn = new GuiButton(1, guiLeft, guiTop, 100, 20, "Go");
                    actionBtn.enabled = true;
                    buttonList.add(actionBtn);
                    buttonList.add(new CustomButton(2, guiLeft, guiTop + 20));
                }
                @Override
                protected void actionPerformed(GuiButton btn) {}
                public static class CustomButton extends GuiButton {
                    public CustomButton(int id, int x, int y) { super(id, x, y, "Custom"); }
                    @Override
                    public void drawButton(Minecraft mc, int mouseX, int mouseY, float partialTicks) {
                        mc.getTextureManager();
                        boolean act = enabled;
                        double vx = Minecraft.getMinecraft().getRenderManager().viewerPosX;
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ExampleCommandAndTile.java"),
            """
            package com.example.vessel;
            import net.minecraft.client.Minecraft;
            import net.minecraft.command.CommandBase;
            import net.minecraft.command.CommandException;
            import net.minecraft.command.ICommandSender;
            import net.minecraft.network.NetworkManager;
            import net.minecraft.network.play.server.SPacketUpdateTileEntity;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.math.BlockPos;
            public class ExampleCommandAndTile extends CommandBase {
                @Override public String getName() { return "ex"; }
                @Override public String getUsage(ICommandSender s) { return "/ex"; }
                @Override public int getRequiredPermissionLevel() { return 2; }
                @Override public boolean checkPermission(MinecraftServer srv, ICommandSender s) { return super.checkPermission(srv, s); }
                @Override public void execute(MinecraftServer srv, ICommandSender s, String[] args) throws CommandException {
                    CoordinateArg arg = parseCoordinate(0.0D, "~1", true);
                    double v = arg.getResult();
                }
                public static class SyncTile extends TileEntity {
                    @Override
                    public void onDataPacket(NetworkManager net, SPacketUpdateTileEntity pkt) {
                        if (Minecraft.getMinecraft().currentScreen instanceof ExampleScreen) {
                            ((ExampleScreen) Minecraft.getMinecraft().currentScreen).initGui();
                        }
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ExampleModLifecycle.java"),
            """
            package com.example.vessel;
            import com.example.accessor.Accessor;
            import com.example.accessor.Accessors;
            import net.minecraft.block.Block;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.ItemModelMesher;
            import net.minecraft.client.renderer.block.model.ModelResourceLocation;
            import net.minecraft.item.Item;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            @Mod(modid = "examplevessel", name = "Example Vessel", version = "1.0")
            public class ExampleModLifecycle {
                public static final ExampleObjects OBJECTS = new ExampleObjects();
                public static final String PREFIX = "examplevessel";
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent e) {
                    MinecraftForge.EVENT_BUS.register(OBJECTS);
                }
                public void clientModels(Item item) {
                    ItemModelMesher mesher = Minecraft.getMinecraft().getRenderItem().getItemModelMesher();
                    mesher.register(item, new ModelResourceLocation(PREFIX + ":MixedCase", "inventory"));
                }
                public static class ExampleObjects {
                    public static final Accessor<Integer> TILE_META = Accessors.findField(net.minecraft.tileentity.TileEntity.class, "blockMetadata", "field_145847_g");
                    @SubscribeEvent
                    public void onRegisterBlocks(RegistryEvent.Register<Block> e) {
                        new ExampleBedBlock().setRegistryName(PREFIX, "securedBed");
                    }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val res = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())

        val outBed = Files.readString(pkgDir.resolve("ExampleBedBlock.java"))
        assertTrue("BedBlock" in outBed && "BedPart.HEAD" in outBed, outBed)
        assertTrue("HORIZONTAL_FACING" in outBed, outBed)
        assertTrue("worldIn.getDimensionType().doesBedWork()" in outBed, outBed)
        assertTrue("player.getBedPosition().orElse(" in outBed, outBed)
        assertTrue("player.clearBedPosition()" in outBed, outBed)
        assertTrue("player.setBedPosition(pos)" in outBed, outBed)
        assertTrue("worldIn.createExplosion(" in outBed && "Explosion.Mode.BREAK" in outBed, outBed)
        assertTrue("((net.minecraft.block.FireBlock) Blocks.FIRE).setFireInfo(" in outBed, outBed)

        val outScreen = Files.readString(pkgDir.resolve("ExampleScreen.java"))
        assertTrue("extends ContainerScreen<SampleContainer>" in outScreen, outScreen)
        assertTrue("super(null, 0);" in outScreen, outScreen)
        assertTrue("this.addButton(actionBtn)" in outScreen || "addButton(actionBtn)" in outScreen, outScreen)
        assertTrue("actionBtn.active = true;" in outScreen, outScreen)
        assertTrue("renderWidget(" in outScreen && "final net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();" in outScreen, outScreen)
        assertTrue("mc.getTextureManager()" in outScreen, outScreen)
        assertTrue("info.getProjectedView().x" in outScreen, outScreen)

        val outCmd = Files.readString(pkgDir.resolve("ExampleCommandAndTile.java"))
        assertTrue("CoordinateArg arg = parseCoordinate(0.0D, \"~1\", true)" in outCmd, outCmd)
        assertTrue("@OnlyIn(Dist.CLIENT)" in outCmd, outCmd)

        val atFile = Files.readString(proj.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("public-f net.minecraft.item.Item field_77777_bU # maxStackSize" in atFile, atFile)
        assertTrue("public net.minecraft.block.FireBlock func_180686_a(Lnet/minecraft/block/Block;II)V # setFireInfo" in atFile, atFile)

        val outMod = Files.readString(pkgDir.resolve("ExampleModLifecycle.java"))
        assertTrue("getModEventBus().register(OBJECTS)" in outMod && "MinecraftForge.EVENT_BUS.register(OBJECTS)" !in outMod, outMod)
        assertTrue("ModporterLegacyResourceLocations.of(PREFIX, \"securedBed\")" in outMod, outMod)
        assertTrue("ModporterLegacyResourceLocations.of(PREFIX + \":MixedCase\")" in outMod, outMod)
        assertTrue(("getItemRenderer()" in outMod || "getRenderItem()" in outMod) && "getItemModelMesher() : null" in outMod && "ModporterLegacyModels.setCustomModelResourceLocation(item, 0," in outMod, outMod)
        assertTrue("new Accessor<Integer>()" in outMod && "ModporterLegacyWorldCompat.getTileMetadata" in outMod, outMod)
    }

    @Test
    fun `migrates conditional createNewTileEntity state logic and legacy silver dye resources`(@TempDir tempDir: Path) {
        val proj = tempDir.resolve("example_dye_bed")
        Files.writeString(
            proj.resolve("gradle.properties").also { Files.createDirectories(it.parent) },
            "mod_version=1.0.0\nmod_id=exampledye\nmod_group=com.example.dye\n",
        )
        val pkgDir = proj.resolve("src/main/java/com/example/dye")
        Files.createDirectories(pkgDir)
        Files.writeString(
            pkgDir.resolve("ExamplePartBedBlock.java"),
            """
            package com.example.dye;
            import net.minecraft.block.BlockBed;
            import net.minecraft.block.ITileEntityProvider;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityBed;
            import net.minecraft.world.World;
            public class ExamplePartBedBlock extends BlockBed implements ITileEntityProvider {
                @Override
                public TileEntity createNewTileEntity(World worldIn, int meta) {
                    if (this.getStateFromMeta(meta).getValue(BlockBed.PART) == EnumPartType.HEAD) {
                        return new TileEntityBed();
                    }
                    return null;
                }
            }
            """.trimIndent(),
        )

        val assets = proj.resolve("src/main/resources/assets/exampledye")
        Files.createDirectories(assets.resolve("blockstates"))
        Files.createDirectories(assets.resolve("models/block"))
        Files.createDirectories(assets.resolve("models/item"))
        Files.writeString(
            assets.resolve("blockstates/flag.json"),
            """
            {
              "variants": {
                "color=white": { "model": "exampledye:block/flag_white" },
                "color=gray": { "model": "exampledye:block/flag_gray" },
                "color=silver": { "model": "exampledye:block/flag_silver" },
                "color=red": { "model": "exampledye:block/flag_red" }
              }
            }
            """.trimIndent(),
        )
        Files.writeString(
            assets.resolve("blockstates/ingot_block.json"),
            """
            {
              "variants": {
                "metal=gold": { "model": "exampledye:block/ingot_gold" },
                "metal=copper": { "model": "exampledye:block/ingot_copper" },
                "metal=silver": { "model": "exampledye:block/ingot_silver" }
              }
            }
            """.trimIndent(),
        )
        for (color in listOf("white", "gray", "silver", "red")) {
            Files.writeString(assets.resolve("models/block/flag_$color.json"), "{ \"parent\": \"block/cube_all\" }")
            Files.writeString(assets.resolve("models/item/flag_$color.json"), "{ \"parent\": \"exampledye:block/flag_$color\" }")
        }

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())
        val resPass = Forge1122To1165ResourcesAndDatapackPass(null).apply(proj)
        assertTrue(resPass.errors.isEmpty(), resPass.errors.joinToString())

        val outBed = Files.readString(pkgDir.resolve("ExamplePartBedBlock.java"))
        assertTrue("TileEntity createTileEntity(net.minecraft.block.BlockState modporterState, net.minecraft.world.IBlockReader modporterReader)" in outBed, outBed)
        assertTrue("modporterState.get(BedBlock.PART) == net.minecraft.state.properties.BedPart.HEAD" in outBed, outBed)
        assertTrue("boolean hasTileEntity(net.minecraft.block.BlockState modporterState)" in outBed, outBed)
        assertTrue("return true;" in outBed && "return false;" in outBed, outBed)
        assertTrue("createTileEntity(this.getDefaultState(), modporterReader)" in outBed, outBed)

        val flagBs = Files.readString(assets.resolve("blockstates/flag.json"))
        assertTrue("\"color=light_gray\"" in flagBs, flagBs)
        assertTrue("\"color=silver\"" !in flagBs, flagBs)
        assertTrue("\"exampledye:block/flag_silver\"" in flagBs, flagBs)

        val ingotBs = Files.readString(assets.resolve("blockstates/ingot_block.json"))
        assertTrue("\"metal=silver\"" in ingotBs && "\"metal=light_gray\"" !in ingotBs, ingotBs)

        val blockAlias = Files.readString(assets.resolve("models/block/flag_light_gray.json"))
        val itemAlias = Files.readString(assets.resolve("models/item/flag_light_gray.json"))
        assertTrue("exampledye:block/flag_silver" in blockAlias, blockAlias)
        assertTrue("exampledye:item/flag_silver" in itemAlias, itemAlias)
    }

    @Test
    fun `rewrites standalone textboxKeyTyped statements and upgrades multi-project custom-config ivy builds`(@TempDir tempDir: Path) {
        val proj = tempDir.resolve("example_multi")
        Files.writeString(
            proj.resolve("gradle.properties").also { Files.createDirectories(it.parent) },
            "mod_version=1.2.0\nmod_id=examplemulti\nmod_group=com.example.multi\n",
        )
        Files.writeString(
            proj.resolve("settings.gradle"),
            """
            rootProject.name = 'example-multi'
            include ':example-core'
            project(':example-core').projectDir = new File('./core')
            include ':missing-sub'
            project(':missing-sub').projectDir = new File('./missing')
            """.trimIndent(),
        )
        val coreDir = proj.resolve("core")
        Files.createDirectories(coreDir.resolve("src/main/java/com/example/core"))
        Files.writeString(
            coreDir.resolve("build.gradle"),
            """
            apply plugin: 'java'
            repositories {
                mavenCentral()
                jcenter()
            }
            dependencies {
                compile 'com.eliotlash.molang:molang:19'
            }
            task sourcesJar(type: Jar) {
                classifier = 'sources'
            }
            """.trimIndent(),
        )
        Files.writeString(
            proj.resolve("build.gradle"),
            """
            configurations {
                includedDependencies
                atDependencies
                buildDependencies
                implementation.extendsFrom(atDependencies)
            }
            repositories {
                ivy {
                    url 'https://github.com'
                    patternLayout {
                        artifact '[organisation]/[module]/releases/download/v[revision]/[module]-[revision].[ext]'
                    }
                    metadataSources { artifact() }
                }
            }
            dependencies {
                compile project(':example-core')
                shade project(':example-core')
                includedDependencies 'org.example:util-lib:2.8.0@jar'
                atDependencies fg.deobf('curse.maven:anim-engine-388172:4020277')
                buildDependencies 'curse.maven:optional-compat-123456:99999'
            }
            jar {
                from { configurations.includedDependencies.collect { zipTree(it) } }
            }
            compileJava {
                classpath = sourceSets.main.compileClasspath + configurations.buildDependencies
            }
            """.trimIndent(),
        )
        val pkgDir = proj.resolve("src/main/java/com/example/multi")
        Files.createDirectories(pkgDir)
        Files.writeString(
            pkgDir.resolve("ExampleInputScreen.java"),
            """
            package com.example.multi;
            import java.io.IOException;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.gui.GuiTextField;
            public class ExampleInputScreen extends GuiScreen {
                private GuiTextField inputA;
                private GuiTextField inputB;
                @Override
                protected void keyTyped(char typedChar, int keyCode) throws IOException {
                    this.inputA.textboxKeyTyped(typedChar, keyCode);
                    if (this.inputB.textboxKeyTyped(typedChar, keyCode)) {
                        super.keyTyped(typedChar, keyCode);
                    }
                }
            }
            """.trimIndent(),
        )

        val gradleRes = Forge1122To1165GradleBuildPass(null).apply(proj)
        assertTrue(gradleRes.errors.isEmpty(), gradleRes.errors.joinToString())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val settingsOut = Files.readString(proj.resolve("settings.gradle"))
        assertTrue("include ':example-core'" in settingsOut, settingsOut)
        assertTrue("project(':example-core').projectDir = new File('./core')" in settingsOut, settingsOut)
        assertFalse("missing-sub" in settingsOut, settingsOut)

        val coreBuildOut = Files.readString(coreDir.resolve("build.gradle"))
        assertTrue("apply plugin: 'java-library'" in coreBuildOut, coreBuildOut)
        assertTrue("api 'com.eliotlash.molang:molang:19'" in coreBuildOut, coreBuildOut)
        assertTrue("archiveClassifier = 'sources'" in coreBuildOut, coreBuildOut)
        assertTrue("JavaLanguageVersion.of(8)" in coreBuildOut, coreBuildOut)
        assertFalse("jcenter()" in coreBuildOut, coreBuildOut)

        val rootBuildOut = Files.readString(proj.resolve("build.gradle"))
        assertTrue("url = uri('https://github.com')" in rootBuildOut, rootBuildOut)
        assertTrue("artifact '[organisation]/[module]/releases/download/v[revision]/[module]-[revision].[ext]'" in rootBuildOut, rootBuildOut)
        assertTrue("shade project(':example-core')" in rootBuildOut, rootBuildOut)
        assertTrue("shade 'org.example:util-lib:2.8.0@jar'" in rootBuildOut, rootBuildOut)
        assertTrue("modporterExternalApi 'curse.maven:anim-engine-388172:4020277'" in rootBuildOut, rootBuildOut)
        assertTrue("modporterExternalApi 'curse.maven:optional-compat-123456:99999'" in rootBuildOut, rootBuildOut)

        val screenOut = Files.readString(pkgDir.resolve("ExampleInputScreen.java"))
        assertTrue("if (this.inputA.charTyped(typedChar, 0) || this.inputA.keyPressed(keyCode, 0, 0))" in screenOut, screenOut)
        assertFalse("\n        (this.inputA.charTyped" in screenOut, screenOut)
        assertTrue("(this.inputB.charTyped(typedChar, 0) || this.inputB.keyPressed(keyCode, 0, 0))" in screenOut, screenOut)
    }

    @Test
    fun `rewrites EntityEntryBuilder, ISTER access transformer, non-entity BipedModel generics, incompatible LayerRenderer, and bounded entity type parameters`() {
        val proj = Files.createTempDirectory(this.temp, "modporter-1122-batch14-animlib")
        val pkgDir = proj.resolve("src/main/java/com/example/animlib")
        Files.createDirectories(pkgDir)
        Files.createDirectories(proj.resolve("src/main/resources"))
        Files.writeString(
            proj.resolve("build.gradle"),
            """
            archivesBaseName = 'animlib'
            minecraft {
                version = "1.12.2-14.23.5.2860"
                mappings = "snapshot_20171003"
            }
            """.trimIndent(),
        )
        Files.writeString(
            proj.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "animlib", "name": "AnimLib", "version": "1.0.0"}]""",
        )
        Files.writeString(
            pkgDir.resolve("AnimConsts.java"),
            """
            package com.example.animlib;
            public class AnimConsts {
                public static final String ModID = "animlib";
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("AnimLibMod.java"),
            """
            package com.example.animlib;
            import java.util.List;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockHorizontal;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.client.model.ModelBiped;
            import net.minecraft.client.renderer.ActiveRenderInfo;
            import net.minecraft.client.renderer.entity.layers.LayerRenderer;
            import net.minecraft.client.renderer.tileentity.TileEntityItemStackRenderer;
            import net.minecraft.client.util.ITooltipFlag;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemArmor;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.TextFormatting;
            import net.minecraft.world.World;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import net.minecraftforge.fml.common.registry.EntityEntry;
            import net.minecraftforge.fml.common.registry.EntityEntryBuilder;
            import org.lwjgl.util.vector.Quaternion;

            @Mod(modid = AnimConsts.ModID, version = "1.0.0")
            public class AnimLibMod {
                @net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)
                @Mod.EventHandler
                public void clientOnlyPreInit(net.minecraftforge.fml.common.event.FMLPreInitializationEvent event) {}

                @SubscribeEvent
                public void registerEntities(RegistryEvent.Register<EntityEntry> event) {
                    event.getRegistry().register(EntityEntryBuilder.create()
                        .entity(SampleEntity.class)
                        .name("Sample")
                        .id(new ResourceLocation(AnimConsts.ModID, "sample"), 0)
                        .tracker(64, 2, true)
                        .build());
                }

                public static Item wireItem(Item it, ResourceLocation rl) {
                    it.setTileEntityItemStackRenderer(new CustomStackRenderer());
                    return it.setRegistryName(rl).setUnlocalizedName("sample");
                }

                public static <E extends EntityLivingBase> double inspectEntity(E ent) {
                    net.minecraftforge.fml.common.FMLCommonHandler.callFuture(new java.util.concurrent.FutureTask<>(() -> {
                        if (net.minecraftforge.fml.common.FMLCommonHandler.instance().getSide() == net.minecraftforge.fml.relauncher.Side.CLIENT) {}
                    }, null));
                    if (ent.isEntityAlive() && !ent.isPlayerSleeping()) {
                        String clean = TextFormatting.getTextWithoutFormattingCodes(ent.getName());
                        Quaternion q = new Quaternion(0f, 0f, 0f, 1f);
                        return ent.height + ActiveRenderInfo.getCameraPosition().y + (Minecraft.getSystemTime() / 50.0) + clean.length() + q.w;
                    }
                    return 0.0;
                }
            }

            class SampleEntity extends EntityLivingBase {
                public SampleEntity(World w) { super(w); }
                @Override public void travel(float s, float v, float f) {
                    if ((Object) this instanceof net.minecraft.client.entity.EntityPlayerSP) {
                        net.minecraft.client.entity.EntityPlayerSP sp = (net.minecraft.client.entity.EntityPlayerSP) (Object) this;
                    }
                    super.travel(s, v, f);
                }
                @Override public Iterable<ItemStack> getArmorInventoryList() { return java.util.Collections.emptyList(); }
                @Override public ItemStack getItemStackFromSlot(EntityEquipmentSlot s) { return ItemStack.EMPTY; }
                @Override public void setItemStackToSlot(EntityEquipmentSlot s, ItemStack st) {}
                @Override public net.minecraft.util.EnumHandSide getPrimaryHand() { return net.minecraft.util.EnumHandSide.RIGHT; }
            }

            abstract class BaseAnimArmor extends ItemArmor {
                public BaseAnimArmor(ArmorMaterial materialIn, int renderIndexIn, EntityEquipmentSlot slot) {
                    super(materialIn, renderIndexIn, slot);
                }
            }

            abstract class BaseArmorModelRenderer<T extends BaseAnimArmor> extends ModelBiped {
                public void syncFrom(ModelBiped other) {
                    this.isRiding = other.isRiding;
                }
            }

            interface CustomModelHolder {}

            abstract class CustomLayerBase<E extends EntityLivingBase> implements LayerRenderer<E> {
                public CustomModelHolder getEntityModel() { return null; }
                public void sync(ModelBase parent, ModelBase child, E ent, float a, float b, float c, float d, float e) {
                    parent.setModelAttributes(child);
                    child.setRotationAngles(a, b, c, d, e, 0.0625F, ent);
                }
                @Override
                public boolean shouldCombineTextures() { return false; }
            }

            class CustomStackRenderer extends TileEntityItemStackRenderer {
                @Override
                public void renderByItem(ItemStack itemStackIn) {}
            }

            class FacedMachineBlock extends Block {
                public FacedMachineBlock() { super(Material.ROCK); }
                public EnumFacing pickFacing(BlockPos pos, EntityLivingBase placer, IBlockState st) {
                    if (st.getProperties().containsKey(BlockHorizontal.FACING)) {
                        return EnumFacing.getDirectionFromEntityLiving(pos, placer);
                    }
                    return EnumFacing.NORTH;
                }
                @Override
                public void addInformation(ItemStack stack, World player, List<String> tooltip, ITooltipFlag advanced) {
                    tooltip.add("Line");
                    super.addInformation(stack, player, tooltip, advanced);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(proj).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val buildOut = Files.readString(proj.resolve("build.gradle"))
        assertTrue("accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')" in buildOut, buildOut)
        val atOut = Files.readString(proj.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("public-f net.minecraft.item.Item ister" in atOut, atOut)

        val modOut = Files.readString(pkgDir.resolve("AnimLibMod.java"))
        assertTrue("if (net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT)" in modOut, modOut)
        assertTrue("modEventBus.addListener(this::clientOnlyPreInit);" in modOut, modOut)
        assertTrue("ModporterLegacyDistCompat.getClientPlayer()" in modOut, modOut)
        assertFalse("EntityPlayerSP" in modOut && "ClientPlayerEntity" in modOut, modOut)
        assertTrue("ModporterLegacyLoader.callFuture(" in modOut, modOut)
        assertTrue("FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT" in modOut, modOut)
        assertFalse("FMLCommonHandler" in modOut, modOut)
        assertTrue("RegistryEvent.Register<net.minecraft.entity.EntityType<?>>" in modOut, modOut)
        assertTrue("ModporterModBusRegistrations.entityEntryBuilder()" in modOut, modOut)
        assertTrue("ModporterLegacyModels.setItemStackRenderer(" in modOut, modOut)
        assertTrue("ModporterModBusRegistrations.noopTranslationKey(" in modOut, modOut)
        assertTrue("ent.isAlive()" in modOut, modOut)
        assertTrue("ent.isSleeping()" in modOut, modOut)
        assertTrue("ent.getName().getString()" in modOut, modOut)
        assertTrue("ent.getHeight()" in modOut, modOut)
        assertTrue("super.travel(new net.minecraft.util.math.vector.Vector3d(" in modOut, modOut)
        assertTrue("public BaseAnimArmor(net.minecraft.item.IArmorMaterial materialIn" in modOut, modOut)
        assertTrue("super(materialIn, slot," in modOut, modOut)
        assertTrue("extends BipedModel<net.minecraft.entity.LivingEntity>" in modOut, modOut)
        assertTrue("this.isSitting = other.isSitting" in modOut, modOut)
        assertFalse("implements LayerRenderer" in modOut, modOut)
        assertFalse("extends net.minecraft.client.renderer.entity.layers.LayerRenderer" in modOut, modOut)
        assertTrue("copyModelAttributesTo(parent)" in modOut, modOut)
        assertTrue("child.setRotationAngles(ent, a, b, c, d, e)" in modOut, modOut)
        assertTrue("func_239207_a_(" in modOut, modOut)
        assertTrue("HorizontalBlock.HORIZONTAL_FACING" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.getDirectionFromEntityLiving(pos, placer)" in modOut, modOut)
        assertTrue("List<net.minecraft.util.text.ITextComponent> tooltip" in modOut, modOut)

        val regOut = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("com.example.animlib.AnimConsts.ModID" in regOut, regOut)
        assertTrue("class EntityEntryBuilderCompat" in regOut, regOut)
        assertTrue("public EntityEntryBuilderCompat<E> spawn(EntityClassification type" in regOut, regOut)
        assertTrue("EntityClassification overrideCls = this.spawnClassification != null ? this.spawnClassification : (this.hasEgg ? null : EntityClassification.MISC);" in regOut, regOut)
        assertTrue("EntityType<?> built = fn.build(rl, range, freq, vel, initialOverride);" in regOut, regOut)
    }

    @Test
    fun `migrates multipart entities optional contracts enumhelper materials gui widgets and worldgen`() {
        val proj = Files.createTempDirectory(this.temp, "modporter-multipart-worldgen")
        val pkgDir = proj.resolve("src/main/java/com/example/adventure")
        val clientDir = proj.resolve("src/main/java/com/example/adventure/client")
        Files.createDirectories(pkgDir)
        Files.createDirectories(clientDir)
        Files.createDirectories(proj.resolve("src/main/resources/META-INF"))

        Files.writeString(
            proj.resolve("src/main/resources/META-INF/adventure_at.cfg"),
            "public net.minecraft.tileentity.TileEntityBanner field_175118_f # patterns\n",
        )
        Files.writeString(
            pkgDir.resolve("AdventureMod.java"),
            """
            package com.example.adventure;

            import java.io.File;
            import java.util.Random;
            import net.minecraft.block.BlockTNT;
            import net.minecraft.block.BlockTorch;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.EnumCreatureAttribute;
            import net.minecraft.entity.IEntityMultiPart;
            import net.minecraft.entity.MultiPartEntityPart;
            import net.minecraft.entity.monster.EntityMob;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.entity.projectile.EntityFireball;
            import net.minecraft.init.Blocks;
            import net.minecraft.init.Items;
            import net.minecraft.init.SoundEvents;
            import net.minecraft.item.EnumDyeColor;
            import net.minecraft.item.Item.ToolMaterial;
            import net.minecraft.item.ItemArmor.ArmorMaterial;
            import net.minecraft.item.ItemBanner;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagList;
            import net.minecraft.tileentity.BannerPattern;
            import net.minecraft.util.DamageSource;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.BlockPos.MutableBlockPos;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.BiomePlains;
            import net.minecraft.world.chunk.IChunkProvider;
            import net.minecraft.world.gen.IChunkGenerator;
            import net.minecraftforge.common.util.EnumHelper;
            import net.minecraftforge.fml.common.IWorldGenerator;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.Mod.EventHandler;
            import net.minecraftforge.fml.common.Optional.Interface;
            import net.minecraftforge.fml.common.Optional.Method;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLServerAboutToStartEvent;
            import net.minecraftforge.fml.common.network.NetworkRegistry;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
            import net.minecraftforge.fml.common.registry.GameRegistry;

            interface ITickCallback {
                void tick();
            }

            @Mod(modid = AdventureMod.MODID, version = "1.0.0")
            public class AdventureMod {
                public static final String MODID = "adventuremod";
                public static final SimpleNetworkWrapper NET = NetworkRegistry.INSTANCE.newSimpleChannel(MODID);
                public static final EnumCreatureAttribute SPIRIT = EnumHelper.addCreatureAttribute("SPIRIT");
                public static final ArmorMaterial SCALE_ARMOR = EnumHelper.addArmorMaterial("scale", "adventuremod:scale", 20, new int[]{2, 5, 6, 2}, 12, SoundEvents.ITEM_ARMOR_EQUIP_IRON, 1.0F);
                public static final ToolMaterial SCALE_TOOL = EnumHelper.addToolMaterial("scale", 2, 500, 6.0F, 2.5F, 14);

                @EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    initFolder(event);
                    EnumCreatureAttribute.values();
                    SPIRIT.name();
                    SCALE_ARMOR.setRepairItem(new ItemStack(Items.IRON_INGOT));
                    SCALE_TOOL.setRepairItem(new ItemStack(Items.IRON_INGOT));
                    GameRegistry.registerWorldGenerator(new SampleWorldGen(), 100);
                    BannerPattern pat = EnumHelper.addEnum(BannerPattern.class, "CREST", new Class<?>[]{String.class, String.class, ItemStack.class}, new Object[]{"adventure_crest", "adv.crest", ItemStack.EMPTY});
                    ItemStack banner = ItemBanner.makeBanner(EnumDyeColor.SILVER, new NBTTagList()).setTranslatableName("item.crest.name");
                }

                private void initFolder(FMLPreInitializationEvent event) {
                    File dir = new File(event.getModConfigurationDirectory(), "adventure");
                }

                @EventHandler
                public void aboutToStart(FMLServerAboutToStartEvent event) {}

                public EntityPlayer resolveSender(MessageContext ctx) {
                    return ctx.side.isClient() ? null : ctx.getServerHandler().player;
                }

                public void broadcast(Entity target, IMessage msg) {
                    NET.sendToAllTracking(msg, target);
                }
            }

            class SampleWorldGen implements IWorldGenerator {
                @Override
                public void generate(Random random, int chunkX, int chunkZ, World world, IChunkGenerator chunkGenerator, IChunkProvider chunkProvider) {
                    MutableBlockPos pos = new MutableBlockPos(chunkX << 4, 64, chunkZ << 4);
                    Biome b = world.getBiome(pos);
                    if (b instanceof BiomePlains) {}
                }
            }

            class CustomTorch extends BlockTorch {
                public IBlockState lit(EnumFacing f) {
                    return Blocks.TORCH.getDefaultState().withProperty(FACING, f);
                }
            }

            class CustomTnt extends BlockTNT {
                @Override
                public void explode(World worldIn, BlockPos pos, IBlockState state, EntityLivingBase igniter) {
                    if (state.getValue(EXPLODE)) {}
                }
            }

            class EnergyBolt extends EntityFireball {
                public EnergyBolt(World worldIn) { super(worldIn); }
                public EnergyBolt(World worldIn, EntityLivingBase shooter, double vx, double vy, double vz) {
                    super(worldIn, shooter, vx, vy, vz);
                }
                public void retarget(EntityLivingBase shooter, Entity victim) {
                    this.shootingEntity = shooter;
                    this.applyEnchantments(this.shootingEntity, victim);
                }
            }

            class SizablePart<T extends IEntityMultiPart> extends MultiPartEntityPart {
                private final float baseW;
                public SizablePart(T parent, String name, float w, float h) {
                    super(parent, name, w, h);
                    this.baseW = w;
                }
            }

            @Interface(iface = "com.optional.external.ISpellUser", modid = "absentmagic")
            class BossGuardian extends EntityMob implements IEntityMultiPart, ITickCallback, com.optional.external.ISpellUser {
                private final MultiPartEntityPart[] parts = new MultiPartEntityPart[1];
                public BossGuardian(World w) {
                    super(w);
                    this.parts[0] = new SizablePart<>(this, "core", 1.0F, 1.0F);
                }
                @Override public World getWorld() { return this.world; }
                @Override public boolean attackEntityFromPart(MultiPartEntityPart part, DamageSource source, float amount) { return false; }
                @Override public Entity[] getParts() { return this.parts; }
                @Override public void onUpdate() { super.onUpdate(); }
                @Override public void tick() { this.hurtResistantTime = 0; }
                @Method(modid = "absentmagic")
                public void castExternalSpell(com.optional.external.Spell s) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            clientDir.resolve("EditorScreen.java"),
            """
            package com.example.adventure.client;

            import java.io.IOException;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.model.ModelChicken;
            import net.minecraftforge.fml.client.config.GuiButtonExt;
            import net.minecraftforge.fml.client.config.GuiCheckBox;
            import net.minecraftforge.fml.client.config.GuiSlider;

            public class EditorScreen extends GuiScreen {
                private GuiButtonExt saveBtn;
                private GuiCheckBox toggleBox;
                private GuiSlider scaleSlider;

                @Override
                public void initGui() {
                    this.saveBtn = new GuiButtonExt(0, 10, 10, 80, 20, "Save");
                    this.toggleBox = new GuiCheckBox(1, 10, 35, "Flag", true);
                    this.scaleSlider = new GuiSlider(2, 10, 60, 100, 16, "Scale ", "%", 0, 100, 50, false, true);
                    this.scaleSlider.enabled = false;
                    this.buttonList.add(this.saveBtn);
                    this.buttonList.add(this.toggleBox);
                    this.buttonList.add(this.scaleSlider);
                }

                @Override
                protected void actionPerformed(GuiButton button) throws IOException {
                    if (button == this.saveBtn && this.toggleBox.isMouseOver()) {}
                }
            }

            class CustomBirdModel extends ModelChicken {
                public CustomBirdModel() {
                    this.chin.isHidden = true;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(proj).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val atOut = Files.readString(proj.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("net.minecraft.tileentity.BannerTileEntity field_175118_f" in atOut, atOut)
        assertTrue("public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78142_a" in atOut, atOut)

        val modOut = Files.readString(pkgDir.resolve("AdventureMod.java"))
        assertFalse("ISpellUser" in modOut, modOut)
        assertFalse("castExternalSpell" in modOut, modOut)
        assertTrue("private void initFolder(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent event)" in modOut, modOut)
        assertTrue("MinecraftForge.EVENT_BUS.addListener(this::aboutToStart);" in modOut, modOut)
        assertTrue("ctx.getSender()" in modOut, modOut)
        assertTrue("ctx.getDirection().getReceptionSide().isClient()" in modOut, modOut)
        assertTrue("PacketDistributor.TRACKING_ENTITY.with(" in modOut, modOut)
        assertTrue("net.minecraft.item.IArmorMaterial SCALE_ARMOR" in modOut, modOut)
        assertTrue("net.minecraft.item.IItemTier SCALE_TOOL" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.makeBanner(DyeColor.LIGHT_GRAY" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.BlockTorch.vanillaTorchState(" in modOut, modOut)
        assertTrue("public void catchFire(" in modOut && "UNSTABLE" in modOut, modOut)
        assertTrue("super(TYPE, shooter, vx, vy, vz, worldIn);" in modOut, modOut)
        assertTrue("this.setShooter(shooter);" in modOut, modOut)
        assertTrue("public net.minecraftforge.entity.PartEntity<?>[] getParts()" in modOut, modOut)
        assertTrue("public boolean isMultipartEntity()" in modOut, modOut)
        assertEquals(1, Regex("""public void tick\(\)""").findAll(modOut).count(), modOut)
        assertFalse("SizablePart(net.minecraft.entity.EntityType" in modOut, modOut)

        val screenOut = Files.readString(clientDir.resolve("EditorScreen.java"))
        assertTrue("this.scaleSlider.active = false;" in screenOut, screenOut)
        assertTrue("extends ChickenModel<" in screenOut, screenOut)
        assertTrue("this.chin.showModel = !(true);" in screenOut, screenOut)
    }

    @Test
    fun `batch 18 to 19 annotation Config, horizontal FACING, tickable subinterface, PaintingType EnumMap, GuiButton and DataSerializer rules`() {
        val proj = Files.createTempDirectory(this.temp, "modporter-1122-batch19")
        val pkgDir = proj.resolve("src/main/java/com/example/fortress")
        val clientDir = pkgDir.resolve("client")
        Files.createDirectories(clientDir)
        Files.createDirectories(proj.resolve("src/main/resources"))

        Files.writeString(
            proj.resolve("build.gradle"),
            """
            archivesBaseName = 'fortress'
            minecraft {
                version = "1.12.2-14.23.5.2860"
                mappings = "snapshot_20171003"
            }
            """.trimIndent(),
        )
        Files.writeString(
            proj.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "fortress", "name": "Fortress", "version": "1.0.0"}]""",
        )
        Files.writeString(
            pkgDir.resolve("FortressConfig.java"),
            """
            package com.example.fortress;

            import net.minecraftforge.common.config.Config;
            import net.minecraftforge.common.config.Config.RequiresMcRestart;
            import net.minecraftforge.common.config.ConfigManager;

            @Config(modid = "fortress")
            public class FortressConfig {
                @RequiresMcRestart
                @Config.RangeInt(min = 1, max = 16)
                public static int dungeonSpacing = 4;

                public static void flush() {
                    ConfigManager.sync("fortress", Config.Type.INSTANCE);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("FortressCore.java"),
            """
            package com.example.fortress;

            import java.io.IOException;
            import java.util.EnumMap;
            import java.util.Map;
            import java.util.UUID;
            import net.minecraft.block.BlockHorizontal;
            import net.minecraft.block.BlockPlanks;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.item.EntityPainting;
            import net.minecraft.init.Blocks;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.nbt.NBTUtil;
            import net.minecraft.network.PacketBuffer;
            import net.minecraft.network.datasync.DataSerializer;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.ITickable;
            import net.minecraft.world.World;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.capabilities.ICapabilityProvider;

            interface ISyncTickable extends ITickable {
                @Override
                default void update() {}
            }

            class CrateBlockBase extends BlockHorizontal {
                protected CrateBlockBase() {
                    super(Material.WOOD);
                }
            }

            class CrateBlock extends CrateBlockBase {
                public IBlockState northState() {
                    EnumFacing[] dirs = EnumFacing.HORIZONTALS;
                    return this.getDefaultState().withProperty(FACING, dirs[0]);
                }

                public static EnumFacing readFacing(IBlockState s) {
                    return s.getValue(CrateBlock.FACING);
                }
            }

            class CrateTile extends TileEntity implements ISyncTickable {
                @Override
                public void update() {
                    ISyncTickable.super.update();
                }
            }

            class SimpleCapProvider<C> implements ICapabilityProvider {
                private final Capability<C> cap;
                private final C inst;
                SimpleCapProvider(Capability<C> cap, C inst) { this.cap = cap; this.inst = inst; }
                @Override public boolean hasCapability(Capability<?> c, EnumFacing f) { return c == cap; }
                @Override public <T> T getCapability(Capability<T> c, EnumFacing f) {
                    return c == cap ? cap.<T>cast(inst) : null;
                }
            }

            class VecSerializer implements DataSerializer<String> {
                @Override public void write(PacketBuffer buf, String value) { buf.writeString(value); }
                @Override public String read(PacketBuffer buf) throws IOException { return buf.readString(32); }
                @Override public net.minecraft.network.datasync.DataParameter<String> createKey(int id) { return new net.minecraft.network.datasync.DataParameter<>(id, this); }
                @Override public String copyValue(String value) { return value; }
            }

            public class FortressCore {
                private final Map<EntityPainting.EnumArt, Integer> artWidths = new EnumMap<>(EntityPainting.EnumArt.class);

                public IBlockState birchPlank() {
                    return Blocks.PLANKS.getDefaultState().withProperty(BlockPlanks.VARIANT, BlockPlanks.EnumType.BIRCH);
                }

                public UUID roundTrip(UUID id) {
                    NBTTagCompound tag = NBTUtil.createUUIDTag(id);
                    return NBTUtil.getUUIDFromTag(tag);
                }

                public void spawnArt(World w, EnumFacing side) {
                    for (EntityPainting.EnumArt a : EntityPainting.EnumArt.values()) {
                        artWidths.put(a, a.sizeX);
                    }
                    EntityPainting p = new EntityPainting(w);
                    p.facingDirection = side;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            clientDir.resolve("FortressWidgets.java"),
            """
            package com.example.fortress.client;

            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.FontRenderer;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.GuiTextField;
            import net.minecraft.client.renderer.entity.RenderLivingBase;
            import net.minecraft.client.renderer.entity.layers.LayerBipedArmor;

            class CustomBtn extends GuiButton {
                public CustomBtn(int id, int x, int y, String text) {
                    super(id, x, y, 60, 20, text);
                }
                @Override
                public boolean mousePressed(Minecraft mc, int mx, int my) {
                    return super.mousePressed(mc, mx, my);
                }
            }

            class NumField extends GuiTextField {
                public NumField(int id, FontRenderer font, int x, int y, int w, int h) {
                    super(id, font, x, y, w, h);
                }
                @Override
                public boolean textboxKeyTyped(char c, int code) {
                    return Character.isDigit(c) && super.textboxKeyTyped(c, code);
                }
            }

            public class FortressWidgets extends LayerBipedArmor {
                public FortressWidgets(RenderLivingBase<?> rendererIn) {
                    super(rendererIn);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(proj).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val cfgOut = Files.readString(pkgDir.resolve("FortressConfig.java"))
        assertTrue("ModporterLegacyConfiguration.Config" in cfgOut, cfgOut)
        assertTrue("RequiresMcRestart" in cfgOut, cfgOut)
        assertTrue("ConfigManager.sync" in cfgOut, cfgOut)

        val coreOut = Files.readString(pkgDir.resolve("FortressCore.java"))
        assertTrue("default void tick()" in coreOut, coreOut)
        assertTrue("ISyncTickable.super.tick();" in coreOut, coreOut)
        assertTrue("with(HORIZONTAL_FACING, dirs[0])" in coreOut, coreOut)
        assertTrue("CrateBlock.HORIZONTAL_FACING" in coreOut, coreOut)
        assertTrue("LazyOptional.empty()" in coreOut && "((T) (Object) (inst))" in coreOut, coreOut)
        assertFalse("throws IOException" in coreOut, coreOut)
        assertTrue("HashMap<" in coreOut && "PaintingType" in coreOut, coreOut)
        assertTrue("BlockPlanks.stateFor(" in coreOut, coreOut)
        assertTrue("ModporterLegacyWorldCompat.createUUIDTag(" in coreOut, coreOut)
        assertTrue("ModporterLegacyWorldCompat.setHangingFacing(" in coreOut, coreOut)

        val widgetsOut = Files.readString(clientDir.resolve("FortressWidgets.java"))
        assertTrue("LivingRenderer<?, ?>" in widgetsOut, widgetsOut)
        assertTrue("mouseClicked(double" in widgetsOut, widgetsOut)
        assertTrue("charTyped(char" in widgetsOut, widgetsOut)
    }

    @Test
    fun `batch 3 nested bytecode remap, transitive models and layers, entity field chains, legacy world storage, and 8-arg addParticle`() {
        assertEquals(
            "net/minecraftforge/registries/IForgeRegistryEntry\$Impl",
            Forge1122To1165GradleBuildPass(null).toJvmInternalName("net.minecraftforge.registries.IForgeRegistryEntry.Impl"),
        )

        val proj = Files.createTempDirectory(this.temp, "modporter-1122-batch3")
        val pkgDir = proj.resolve("src/main/java/com/example/bastion")
        val clientDir = pkgDir.resolve("client")
        Files.createDirectories(clientDir)
        Files.createDirectories(proj.resolve("src/main/resources"))

        Files.writeString(
            proj.resolve("build.gradle"),
            """
            archivesBaseName = 'bastion'
            minecraft {
                version = "1.12.2-14.23.5.2860"
                mappings = "snapshot_20171003"
            }
            """.trimIndent(),
        )
        Files.writeString(
            proj.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "bastion", "name": "Bastion", "version": "1.0.0"}]""",
        )

        Files.writeString(
            pkgDir.resolve("BastionEntitiesAndWorld.java"),
            """
            package com.example.bastion;

            import com.google.common.base.Optional;
            import it.unimi.dsi.fastutil.ints.IntArrayList;
            import it.unimi.dsi.fastutil.ints.IntList;
            import java.util.Random;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.ai.EntityAIBase;
            import net.minecraft.entity.ai.EntityAITasks;
            import net.minecraft.init.Blocks;
            import net.minecraft.network.datasync.DataParameter;
            import net.minecraft.network.datasync.DataSerializers;
            import net.minecraft.network.datasync.EntityDataManager;
            import net.minecraft.pathfinding.PathNavigateGround;
            import net.minecraft.potion.Potion;
            import net.minecraft.util.EnumParticleTypes;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.MathHelper;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
            import net.minecraft.world.gen.IChunkGenerator;

            class CustomEffectBase extends Potion {
                protected CustomEffectBase() { super(false, 0xFFFFFF); }
            }

            class CustomEffectSub extends CustomEffectBase {
                public boolean check() { return this.isBadEffect(); }
            }

            class CustomGoalBase extends EntityAIBase {
                @Override public boolean shouldExecute() { return false; }
                @Override public boolean isInterruptible() { return false; }
            }

            class CustomGoalSub extends CustomGoalBase {
                @Override public void updateTask() {}
            }

            class CustomNav extends PathNavigateGround {
                public CustomNav(net.minecraft.entity.EntityLiving e, World w) { super(e, w); this.setEnterDoors(true); }
            }

            public class CasterEntity extends EntityLivingBase {
                private static final DataParameter<net.minecraft.nbt.NBTTagCompound> TAG = EntityDataManager.createKey(CasterEntity.class, DataSerializers.COMPOUND_TAG);
                public EntityLivingBase caster;
                public CasterEntity(World w) { super(w); }
                public void pulse(BlockPos pos, Random r) {
                    this.world.scheduleUpdate(pos, Blocks.STONE, MathHelper.getInt(r, 10, 30));
                    this.world.spawnParticle(EnumParticleTypes.FLAME, true, pos.getX(), pos.getY(), pos.getZ(), 0.1D, 0.2D, 0.3D);
                    IntList ids = new IntArrayList();
                    ids.forEach((int v) -> { int k = v + 1; });
                }
                @Override protected void entityInit() { super.entityInit(); }
                @Override public void readEntityFromNBT(net.minecraft.nbt.NBTTagCompound nbt) {}
                @Override public void writeEntityToNBT(net.minecraft.nbt.NBTTagCompound nbt) {}
            }

            class OptionalConsumer {
                public void read(Optional<IBlockState> opt) {
                    IBlockState s = opt.or(Blocks.AIR.getDefaultState());
                    Optional<IBlockState> n = Optional.absent();
                }
            }

            class ProfiledGoals extends EntityAITasks {
                public ProfiledGoals(net.minecraft.profiler.Profiler p) { super(p); }
            }

            public class BastionEntitiesAndWorld {
                public void chunkAndGoalWork(World w, BlockPos pos, Chunk chunk) {
                    ExtendedBlockStorage storage = chunk.getBlockStorageArray()[pos.getY() >> 4];
                    if (storage == Chunk.NULL_BLOCK_STORAGE) {
                        storage = new ExtendedBlockStorage(pos.getY() >> 4 << 4, w.provider.hasSkyLight());
                    }
                    storage.blockRefCount += 1;
                    w.checkLightFor(net.minecraft.world.EnumSkyBlock.BLOCK, pos);
                    net.minecraft.entity.ai.attributes.AttributeModifier mod = new net.minecraft.entity.ai.attributes.AttributeModifier("k", 1.0D, 0).setSaved(false);
                    mod.setSaved(false);
                    ProfiledGoals tasks = new ProfiledGoals(w.profiler);
                    tasks.taskEntries.size();
                }
            }
            """.trimIndent(),
        )

        Files.writeString(
            clientDir.resolve("BastionClient.java"),
            """
            package com.example.bastion.client;

            import com.example.bastion.CasterEntity;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.model.ModelBiped;
            import net.minecraft.client.model.ModelBox;
            import net.minecraft.client.model.ModelRenderer;
            import net.minecraft.client.particle.IParticleFactory;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.renderer.entity.RenderLiving;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.client.renderer.entity.layers.LayerRenderer;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.world.World;
            import net.minecraftforge.client.event.GuiScreenEvent;

            class ArmorBaseModel extends ModelBiped {
                public ArmorBaseModel(float s, int tw, int th) { super(s, 0.0F, tw, th); }
                public void renderCustom(Entity e, BastionRenderer<?> r) {}
                public void copyBox(ModelRenderer target, ModelRenderer source) {
                    target.offsetX = source.offsetX;
                    copyModelAngles(this.bipedHead, this.bipedHeadwear);
                    this.bipedHead.cubeList.add(new ModelBox(this.bipedHead, 0, 0, 0F, 0F, 0F, 4, 4, 4, 0.0F, false));
                }
            }

            class ArmorCrownModel extends ArmorBaseModel {
                public ArmorCrownModel(float s) { super(s, 32, 32); }
                @Override public void renderCustom(Entity e, BastionRenderer<?> r) {}
                public void hideParts() { this.bipedHead.isHidden = true; }
            }

            class GlowLayer implements LayerRenderer<EntityLivingBase> {
                @Override
                public void doRenderLayer(EntityLivingBase e, float a, float b, float c, float d, float f, float g, float s) {
                    this.getEntityModel().render(e, a, b, d, f, g, s);
                }
                @Override public boolean shouldCombineTextures() { return false; }
            }

            class BastionRenderer<T extends CasterEntity> extends RenderLiving<T> {
                public BastionRenderer(RenderManager rm) {
                    super(rm, new ArmorBaseModel(0.0F, 64, 64), 0.5F);
                    this.addLayer(new GlowLayer());
                }
                @Override protected ResourceLocation getEntityTexture(T entity) {
                    double px = entity.caster.posX;
                    this.mainModel.isSitting = px > 0;
                    return new ResourceLocation("bastion", "textures/entity/test.png");
                }
            }

            class BastionParticleFactory implements IParticleFactory {
                @Override
                public Particle createParticle(int particleID, World worldIn, double xCoordIn, double yCoordIn, double zCoordIn, double xSpeedIn, double ySpeedIn, double zSpeedIn, int... p_178902_15_) {
                    return null;
                }
            }

            public class BastionClient extends GuiScreen {
                public void setup(GuiScreenEvent.InitGuiEvent.Post event) {
                    GuiButton btn = new GuiButton(4, 10, 20, "Go");
                    event.getButtonList().add(btn);
                    int id = btn.id;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(proj).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val coreOut = Files.readString(pkgDir.resolve("BastionEntitiesAndWorld.java"))
        assertTrue("public boolean isPreemptible()" in coreOut, coreOut)
        assertTrue("public void tick()" in coreOut, coreOut)
        assertTrue("this.setBreakDoors(true);" in coreOut, coreOut)
        assertTrue("scheduleTick(pos, Blocks.STONE, MathHelper.nextInt(r, 10, 30))" in coreOut, coreOut)
        assertTrue("addParticle(ParticleTypes.FLAME, true, pos.getX(), pos.getY(), pos.getZ(), 0.1D, 0.2D, 0.3D)" in coreOut, coreOut)
        assertTrue("(java.util.function.IntConsumer)" in coreOut, coreOut)
        assertTrue("import java.util.Optional;" in coreOut && "opt.orElse(" in coreOut && "Optional.empty()" in coreOut, coreOut)
        assertTrue("ModporterLegacyWorldCompat.NULL_BLOCK_STORAGE" in coreOut, coreOut)
        assertTrue("ModporterLegacyWorldCompat.LegacyGoalSelector" in coreOut, coreOut)
        assertTrue("new ProfiledGoals(w.getProfiler())" in coreOut, coreOut)
        assertFalse("checkLightFor" in coreOut || "\ntrue;" in coreOut || "mod;" in coreOut || ".setSaved(" in coreOut, coreOut)
        assertTrue("AttributeModifier.Operation.byId(0)" in coreOut, coreOut)

        val clientOut = Files.readString(clientDir.resolve("BastionClient.java"))
        assertTrue("class ArmorCrownModel<T extends net.minecraft.entity.LivingEntity> extends ArmorBaseModel<T>" in clientOut, clientOut)
        assertTrue("ModporterLegacyModels.setOffsetX(target" in clientOut, clientOut)
        assertTrue("(this.bipedHeadwear).copyModelAngles(this.bipedHead)" in clientOut, clientOut)
        assertTrue("ModporterLegacyModels.addLegacyBox(this.bipedHead" in clientOut, clientOut)
        assertTrue("this.bipedHead.showModel = !(true);" in clientOut, clientOut)
        assertTrue("AtlasTexture.LOCATION_BLOCKS_TEXTURE" in clientOut, clientOut)
        assertTrue("((net.minecraft.client.renderer.entity.layers.LayerRenderer) (new GlowLayer(this)))" in clientOut, clientOut)
        assertTrue("double px = entity.caster.getPosX();" in clientOut, clientOut)
        assertTrue("this.entityModel.isSitting" in clientOut, clientOut)
        assertTrue("makeParticle(" in clientOut, clientOut)
        assertTrue("event.addWidget(btn);" in clientOut, clientOut)
        assertTrue("ModporterLegacyGuiConfig.getWidgetId(btn)" in clientOut, clientOut)
    }

    @Test
    fun `batch 4 throwables living eye height move helper navigator layers dispenser and iworld rewrites`() {
        val proj = Files.createTempDirectory(this.temp, "mp1165-batch4")
        Files.writeString(
            proj.resolve("build.gradle"),
            """
            buildscript { repositories { mavenCentral() } dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = '1.0.0'
            group = 'com.example.citadel'
            archivesBaseName = 'citadel'
            minecraft { version = '1.12.2-14.23.5.2860'; mappings = 'snapshot_20171003' }
            """.trimIndent(),
        )
        val srcDir = proj.resolve("src/main/java/com/example/citadel")
        val clientDir = srcDir.resolve("client")
        Files.createDirectories(clientDir)

        Files.writeString(
            srcDir.resolve("CitadelMod.java"),
            """
            package com.example.citadel;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockDispenser;
            import net.minecraft.block.BlockLever;
            import net.minecraft.block.material.Material;
            import net.minecraft.dispenser.BehaviorDefaultDispenseItem;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.IProjectile;
            import net.minecraft.entity.SharedMonsterAttributes;
            import net.minecraft.entity.ai.EntityMoveHelper;
            import net.minecraft.entity.ai.EntityAITarget;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.entity.projectile.EntityThrowable;
            import net.minecraft.init.SoundEvents;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.ItemTier;
            import net.minecraft.pathfinding.NodeProcessor;
            import net.minecraft.pathfinding.PathNavigateGround;
            import net.minecraft.pathfinding.PathNodeType;
            import net.minecraft.pathfinding.PathPoint;
            import net.minecraft.util.DamageSource;
            import net.minecraft.util.EnumHand;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.storage.AnvilChunkLoader;
            import net.minecraft.world.chunk.storage.RegionFileCache;
            import net.minecraft.world.storage.loot.LootTables;
            import net.minecraftforge.common.DimensionManager;
            import net.minecraftforge.event.world.WorldEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLInitializationEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import java.io.DataInputStream;
            import java.io.File;

            @Mod(modid = "citadel", name = "Citadel", version = "1.0.0")
            public class CitadelMod {
                @Mod.EventHandler
                public static void init(FMLInitializationEvent evt) {
                    File root = DimensionManager.getCurrentSaveRootDirectory();
                    Object loot = LootTables.ENTITIES_VINDICATION_ILLAGER;
                    Object snd = SoundEvents.ENTITY_LIGHTNING_THUNDER;
                    Object facing = BlockLever.FACING;
                    BlockDispenser.DISPENSE_BEHAVIOR_REGISTRY.putObject(new Item(new Item.Properties()), new BehaviorDefaultDispenseItem() {
                        @Override
                        protected ItemStack dispenseStack(net.minecraft.dispenser.IBlockSource source, ItemStack stack) {
                            this.successful = false;
                            return stack;
                        }
                    });
                }

                public static class CitadelDagger extends Item {
                    public CitadelDagger(Item.ToolMaterial mat) { super(new Item.Properties()); }
                }

                public static class CitadelPhylactery extends Block {
                    public CitadelPhylactery() { super(Material.GLASS); }
                    @Override
                    public void onPlayerDestroy(World worldIn, BlockPos pos, net.minecraft.block.state.IBlockState state) {
                        worldIn.createExplosion(null, pos.getX(), pos.getY(), pos.getZ(), 1.5F, true);
                        boolean full = worldIn.isBlockFullCube(pos);
                        boolean norm = worldIn.isBlockNormalCube(pos, false);
                    }
                }

                @SubscribeEvent
                public static void onWorldLoad(WorldEvent.Load event) {
                    if (event.getWorld().isRemote) return;
                    World w = event.getWorld();
                    RegionFileCache.clearRegionFileReferences();
                    AnvilChunkLoader loader = (AnvilChunkLoader) w.getChunkProvider().chunkLoader;
                    try { DataInputStream dis = RegionFileCache.getChunkInputStream(loader.chunkSaveLocation, 0, 0); } catch (Exception ignored) {}
                }

                public static class Bolt extends EntityThrowable {
                    public Bolt(World world, EntityLivingBase thrower) { super(world, thrower); }
                    public void inspect() {
                        this.thrower = null;
                        EntityLivingBase t = this.getThrower();
                        float e = t.eyeHeight;
                    }
                    public int getType() { return 2; }
                    @Override public float getEyeHeight() { return 0.1F; }
                }

                public static class Beast extends EntityLiving {
                    private double hp = 30.0D;
                    public Beast(World w) { super(w); }
                    @Override protected void applyEntityAttributes() {
                        this.getEntityAttribute(SharedMonsterAttributes.MAX_HEALTH).setBaseValue(this.hp);
                        this.getEntityAttribute(SharedMonsterAttributes.ATTACK_DAMAGE).setBaseValue(5.0D);
                    }
                    @Override public float getEyeHeight() { return 1.2F; }
                    @Override protected void dropEquipment(boolean hit, int looting) {
                        super.dropEquipment(hit, looting);
                        this.dropLoot(hit, looting, DamageSource.GENERIC);
                    }
                    public void check() {
                        this.setSize(1.0F, 2.0F);
                        boolean inv = this.isEntityInvulnerable(DamageSource.GENERIC);
                        double d = this.getDistanceSq(new BlockPos(1, 2, 3));
                        int b = new Bolt(this.world, this).getType();
                    }
                }

                public static class DirectMoveHelper extends EntityMoveHelper {
                    public DirectMoveHelper(EntityLiving mob) { super(mob); }
                    @Override public void onUpdateMoveHelper() { double x = this.entity.posX; }
                }

                public static class CustomTarget extends EntityAITarget {
                    public CustomTarget(net.minecraft.entity.EntityCreature c) { super(c, false); }
                    @Override public boolean shouldExecute() { return this.taskOwner.hasHome(); }
                }

                public static class CustomNav extends PathNavigateGround {
                    public CustomNav(EntityLiving e, World w) { super(e, w); }
                    @Override public float getPathSearchRange() { return 64F; }
                    @Override public void onUpdateNavigation() { super.onUpdateNavigation(); }
                }

                public static class CustomProc extends NodeProcessor {
                    @Override public PathPoint getStart() { return null; }
                    @Override public PathPoint getPathPointToCoords(double x, double y, double z) { return null; }
                    @Override public int findPathOptions(PathPoint[] o, PathPoint c, PathPoint t, float m) { return 0; }
                    @Override public PathNodeType getPathNodeType(IBlockAccess a, int x, int y, int z, EntityLiving e, int xs, int ys, int zs, boolean bd, boolean ed) { return PathNodeType.OPEN; }
                    @Override public PathNodeType getPathNodeType(IBlockAccess a, int x, int y, int z) { return PathNodeType.OPEN; }
                }
            }
            """.trimIndent(),
        )

        Files.writeString(
            clientDir.resolve("CitadelClient.java"),
            """
            package com.example.citadel.client;
            import com.example.citadel.CitadelMod;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.client.model.ModelRenderer;
            import net.minecraft.client.renderer.entity.RenderLiving;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.client.renderer.entity.layers.LayerRenderer;
            import net.minecraft.util.ResourceLocation;

            public class CitadelClient {
                public static abstract class BaseLayer implements LayerRenderer<CitadelMod.Beast> {
                    protected final BeastRenderer parentRenderer;
                    protected BaseLayer(BeastRenderer r) { this.parentRenderer = r; }
                }
                public static class GlowLayer<T extends CitadelMod.Beast> implements LayerRenderer<T> {
                    public GlowLayer(RenderLiving<T> r) {}
                    @Override public void doRenderLayer(T e, float a, float b, float pt, float c, float d, float f, float s) {}
                    @Override public boolean shouldCombineTextures() { return false; }
                }
                public static class BeastRenderer extends RenderLiving<CitadelMod.Beast> {
                    public ModelBase altModel;
                    public BeastRenderer(RenderManager rm) {
                        super(rm, new ModelBase() {}, 0.5F);
                        this.addLayer(new GlowLayer<>(this));
                    }
                    public void swap(CitadelMod.Beast b, ModelRenderer part) {
                        part.offsetX = 1.0F;
                        float r = part.offsetX;
                        this.mainModel = this.altModel;
                        this.bindTexture(new ResourceLocation("citadel", "a.png"));
                    }
                    @Override public ResourceLocation getEntityTexture(CitadelMod.Beast e) { return null; }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(proj).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(proj).errors.isEmpty())
        val apiRes = Forge1122To1165TypedApiPass(null).apply(proj)
        assertTrue(apiRes.errors.isEmpty(), apiRes.errors.joinToString())

        val modOut = Files.readString(srcDir.resolve("CitadelMod.java"))
        assertTrue("(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent modporterEvt) -> CitadelMod.init(modporterEvt)" in modOut, modOut)
        assertTrue("ModporterLegacyLoader.getCurrentSaveRootDirectory()" in modOut, modOut)
        assertTrue("DispenserBlock.registerDispenseBehavior(" in modOut, modOut)
        assertTrue("this.setSuccessful(false);" in modOut, modOut)
        assertTrue("CitadelDagger(net.minecraft.item.IItemTier mat)" in modOut, modOut)
        assertTrue("if (event.getWorld().isRemote())" in modOut, modOut)
        assertTrue("World w = ((net.minecraft.world.World) (event.getWorld()));" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.getAnvilChunkLoader(w)" in modOut, modOut)
        assertTrue("(worldIn).getBlockState(pos).isSolid()" in modOut, modOut)
        assertTrue("(worldIn).getBlockState(pos).isNormalCube(worldIn, pos)" in modOut, modOut)
        assertTrue("super(type, thrower, worldIn)" in modOut || "super(TYPE, thrower, world)" in modOut, modOut)
        assertTrue("this.setShooter(null);" in modOut, modOut)
        assertTrue("t.getEyeHeight()" in modOut, modOut)
        assertTrue("protected float getEyeHeight(net.minecraft.entity.Pose" in modOut, modOut)
        assertTrue("protected float getStandingEyeHeight(net.minecraft.entity.Pose" in modOut, modOut)
        assertTrue("protected void dropSpecialItems(net.minecraft.util.DamageSource modporterDamageSource, int looting, boolean hit)" in modOut, modOut)
        assertTrue("createMutableAttribute(net.minecraft.entity.ai.attributes.Attributes.ATTACK_DAMAGE, 5.0D)" in modOut, modOut)
        assertFalse("MAX_HEALTH, this.hp" in modOut, modOut)
        assertTrue("this.mob.getPosX()" in modOut, modOut)
        assertTrue("((this.goalOwner).getMaximumHomeDistance() != -1.0F)" in modOut, modOut)
        assertTrue("public void tick()" in modOut, modOut)
        assertTrue("FlaggedPathPoint func_224768_a" in modOut, modOut)
        assertTrue("getModEntityType()" in modOut, modOut)

        val clientOut = Files.readString(clientDir.resolve("CitadelClient.java"))
        assertTrue("super((net.minecraft.client.renderer.entity.IEntityRenderer) r);" in clientOut, clientOut)
        assertTrue("this.addLayer(((net.minecraft.client.renderer.entity.layers.LayerRenderer) (new GlowLayer<CitadelMod.Beast>(this))));" in clientOut, clientOut)
        assertTrue("ModporterLegacyModels.setOffsetX(part, (float) (1.0F))" in clientOut, clientOut)
        assertTrue("float r = com.example.citadel.ModporterLegacyModels.getOffsetX(part);" in clientOut, clientOut)
        assertTrue("MobRenderer<CitadelMod.Beast, net.minecraft.client.renderer.entity.model.EntityModel<CitadelMod.Beast>>" in clientOut, clientOut)

        val atOut = Files.readString(proj.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("public-f net.minecraft.item.Item ister" in atOut, atOut)
    }

    @Test
    fun `migrates indirect materials, block enums, world helpers, optional call-site keepers, and particle compat`() {
        val projectDir = Files.createTempDirectory(this.temp, "modporter-batch5-test")
        try {
            Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                buildscript {
                    repositories { maven { url = 'https://files.minecraftforge.net/maven' } }
                    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' }
                }
                apply plugin: 'net.minecraftforge.gradle.forge'
                version = '1.0'
                group = 'com.example.bastion'
                archivesBaseName = 'bastion'
                minecraft { version = '1.12.2-14.23.5.2860'; mappings = 'snapshot_20171003' }
                """.trimIndent(),
            )
            val resDir = projectDir.resolve("src/main/resources/META-INF")
            Files.createDirectories(resDir)
            Files.writeString(resDir.resolve("accesstransformer.cfg"), "# registeredLootTables\n")
            Files.writeString(
                projectDir.resolve("src/main/resources/mcmod.info"),
                """[{"modid":"bastion","name":"Bastion","version":"1.0","mcversion":"1.12.2"}]""",
            )
            val srcDir = projectDir.resolve("src/main/java/com/example/bastion")
            Files.createDirectories(srcDir)
            Files.writeString(
                srcDir.resolve("BastionMod.java"),
                """
                package com.example.bastion;

                import com.google.common.collect.Multimap;
                import net.minecraft.block.BlockDoor;
                import net.minecraft.block.BlockHugeMushroom;
                import net.minecraft.block.BlockLever;
                import net.minecraft.block.BlockSkull;
                import net.minecraft.block.BlockSlab;
                import net.minecraft.block.BlockStairs;
                import net.minecraft.block.material.Material;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.particle.IParticleFactory;
                import net.minecraft.client.particle.Particle;
                import net.minecraft.client.renderer.BufferBuilder;
                import net.minecraft.client.renderer.vertex.VertexFormat;
                import net.minecraft.client.resources.data.MetadataSerializer;
                import net.minecraft.client.util.ITooltipFlag;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityList;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.IEntityMultiPart;
                import net.minecraft.entity.MoverType;
                import net.minecraft.entity.MultiPartEntityPart;
                import net.minecraft.entity.ai.EntityAITasks;
                import net.minecraft.entity.ai.attributes.AttributeModifier;
                import net.minecraft.entity.passive.EntityHorse;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.player.EntityPlayerMP;
                import net.minecraft.entity.projectile.EntityThrowable;
                import net.minecraft.init.Blocks;
                import net.minecraft.init.SoundEvents;
                import net.minecraft.inventory.Container;
                import net.minecraft.inventory.EntityEquipmentSlot;
                import net.minecraft.inventory.Slot;
                import net.minecraft.item.EnumAction;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemArmor;
                import net.minecraft.item.ItemStack;
                import net.minecraft.item.ItemSword;
                import net.minecraft.nbt.NBTTagCompound;
                import net.minecraft.profiler.Profiler;
                import net.minecraft.tileentity.TileEntityMobSpawner;
                import net.minecraft.tileentity.TileEntitySkull;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.EnumHand;
                import net.minecraft.util.EnumParticleTypes;
                import net.minecraft.util.Mirror;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.util.Rotation;
                import net.minecraft.util.math.AxisAlignedBB;
                import net.minecraft.util.math.BlockPos;
                import net.minecraft.util.math.Vec3d;
                import net.minecraft.world.World;
                import net.minecraft.world.WorldServer;
                import net.minecraft.world.chunk.storage.AnvilChunkLoader;
                import net.minecraft.world.chunk.storage.RegionFileCache;
                import net.minecraft.world.gen.IChunkGenerator;
                import net.minecraftforge.common.util.Constants;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.common.Optional;
                import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
                import net.minecraftforge.fml.common.registry.EntityRegistry;

                @Mod(modid = "bastion", version = "1.0")
                public class BastionMod {
                    public static void registerEntities() {
                        EntityRegistry.registerModEntity(new ResourceLocation("bastion", "spell_caster"), SpellCasterEntity.class, "spell_caster", 0, new BastionMod(), 64, 1, true);
                        EntityRegistry.registerModEntity(new ResourceLocation("bastion", "bolt_part"), BoltPart.class, "bolt_part", 1, new BastionMod(), 64, 1, true);
                    }
                    public interface IProxy { World getWorld(MessageContext ctx); }
                    public static IProxy proxy;
                    public void handleMsg(MessageContext ctx) {
                        World w = proxy.getWorld(ctx);
                    }
                    public void useWorldAndBlocks(World w, WorldServer ws, BlockPos pos, IBlockState st, Mirror m, Rotation r, TileEntityMobSpawner spawner, TileEntitySkull skull, EntityPlayer player, AxisAlignedBB bb, MetadataSerializer meta, BufferBuilder vb, IParticleFactory factory) throws Exception {
                        IBlockState slab = Blocks.STONE_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.TOP);
                        BlockDoor.EnumDoorHalf dh = BlockDoor.EnumDoorHalf.LOWER;
                        BlockDoor.EnumHingePosition hp = BlockDoor.EnumHingePosition.RIGHT;
                        BlockStairs.EnumHalf sh = BlockStairs.EnumHalf.TOP;
                        BlockStairs.EnumShape ss = BlockStairs.EnumShape.INNER_LEFT;
                        IBlockState lev = Blocks.LEVER.getDefaultState().withProperty(BlockLever.FACING, BlockLever.EnumOrientation.DOWN_X);
                        IBlockState mush = Blocks.BROWN_MUSHROOM_BLOCK.getDefaultState().withProperty(BlockHugeMushroom.VARIANT, BlockHugeMushroom.EnumType.NORTH_WEST);
                        IBlockState rotated = st.withMirror(m).withRotation(r);
                        EnumFacing skFace = st.getValue(BlockSkull.FACING);
                        int skRot = skull.skullRotation;
                        skull.setSkullRotation(skRot);
                        int flags = Constants.BlockFlags.NO_OBSERVERS;
                        Material mat = Material.VINE;
                        long seed = w.getSeed();
                        boolean col = w.collidesWithAnyBlock(bb);
                        AnvilChunkLoader acl = (AnvilChunkLoader) w.getChunkProvider().chunkLoader;
                        RegionFileCache.clearRegionFileReferences();
                        Class<?> ec = EntityList.getClassFromName("minecraft:zombie");
                        IChunkGenerator cg = ((WorldServer) w).getChunkProvider().chunkGenerator;
                        spawner.getSpawnerBaseLogic().setEntityId(new ResourceLocation("minecraft:zombie"));
                        NBTTagCompound snbt = spawner.writeToNBT(new NBTTagCompound());
                        w.spawnParticle(EnumParticleTypes.BLOCK_CRACK, 0, 1, 2, 0, 0, 0);
                        ws.spawnParticle((EntityPlayerMP) player, EnumParticleTypes.SPELL_WITCH, false, 0, 1, 2, 4, 0.1D, 0.2D, 0.3D, 0.4D);
                        int tpv = Minecraft.getMinecraft().gameSettings.thirdPersonView == 2 ? 1 : 0;
                        VertexFormat fmt = vb.getVertexFormat();
                        fmt.getElements().get(0).getUsage().preDraw(fmt, 0, fmt.getSize(), vb.getByteBuffer());
                        meta.parseMetadataSection("pack", null);
                        Particle p = factory.createParticle(0, w, 0, 1, 2, 0, 0, 0);
                        String reach = EntityPlayer.REACH_DISTANCE.getName();
                        w.getEntitiesWithinAABB(EntityLivingBase.class, bb, ent -> ent.posX > 0.0D);
                    }
                }

                class BaseWeapon extends ItemSword {
                    public BaseWeapon(ToolMaterial mat) { super(mat); }
                }
                class DaggerWeapon extends BaseWeapon {
                    public DaggerWeapon(ToolMaterial mat) { super(mat); }
                    @Override public EnumAction getItemUseAction(ItemStack s) { return EnumAction.BLOCK; }
                    @Override public boolean isRepairable() { return false; }
                    @Override public Multimap<String, AttributeModifier> getAttributeModifiers(EntityEquipmentSlot slot, ItemStack stack) {
                        Multimap<String, AttributeModifier> map = super.getAttributeModifiers(slot, stack);
                        map.removeAll(EntityPlayer.REACH_DISTANCE.getName());
                        return map;
                    }
                    public void checkDur(ItemStack st) { int d = this.getMaxItemUseDuration(st); }
                }
                class DyableChest extends ItemArmor {
                    public DyableChest(ArmorMaterial m) { super(m, 0, EntityEquipmentSlot.CHEST); }
                    @Override public boolean hasOverlay(ItemStack st) { return true; }
                    @Override public boolean hasColor(ItemStack st) { return this.getArmorMaterial() == ArmorMaterial.DIAMOND || super.hasColor(st); }
                }
                class GearContainer extends Container {
                    public GearContainer(net.minecraft.inventory.IInventory inv) {
                        this.addSlotToContainer(new Slot(inv, 0, 8, 8) {
                            @Override public String getSlotTexture() { return ItemArmor.EMPTY_SLOT_NAMES[0]; }
                        });
                    }
                    @Override public boolean canInteractWith(EntityPlayer playerIn) { return true; }
                }
                class CustomGoalTasks extends EntityAITasks {
                    private final Profiler prof;
                    public CustomGoalTasks(Profiler p) { super(p); this.prof = p; }
                }
                class BoltPart extends MultiPartEntityPart {
                    public BoltPart(IEntityMultiPart parent) { super(parent, "seg", 1.0F, 1.0F); }
                    @Override public void onUpdate() {}
                }
                @Optional.Interface(iface = "com.absent.ISpell", modid = "absentmod")
                class SpellCasterEntity extends EntityThrowable implements com.absent.ISpell {
                    public SpellCasterEntity(World w) { super(w); }
                    @Override public void move(MoverType t, double x, double y, double z) { super.move(t, x, y, z); }
                    @Override public void onUpdate() { if (this.getThrower() != null && this.getThrower().posX > 0.0D) {} }
                    @Optional.Method(modid = "absentmod")
                    public void triggerSpell() {}
                }
                class SpellUser {
                    public void use(SpellCasterEntity e, BoltPart seg) {
                        e.triggerSpell();
                        seg.onUpdate();
                    }
                }
                """.trimIndent(),
            )

            assertTrue(Forge1122To1165GradleBuildPass(null).apply(projectDir).errors.isEmpty())
            assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(projectDir).errors.isEmpty())
            val res = Forge1122To1165TypedApiPass(null).apply(projectDir)
            assertTrue(res.errors.isEmpty(), res.errors.joinToString())

            val out = Files.readString(srcDir.resolve("BastionMod.java"))
            assertTrue("proxy.getWorld(ctx)" in out, out)
            assertFalse("getServerWorld(proxy, ctx)" in out, out)
            assertTrue("Blocks.STONE_SLAB.getDefaultState().with(SlabBlock.TYPE, net.minecraft.state.properties.SlabType.TOP)" in out, out)
            assertTrue("ModporterLegacyBlockEnums.BlockLeverEnumOrientation.withLeverOrientation(" in out, out)
            assertTrue("ModporterLegacyWorldCompat.BlockHugeMushroom.apply(" in out, out)
            assertTrue("st.mirror(m).rotate(r)" in out, out)
            assertTrue("ModporterLegacyWorldCompat.getSkullFacing(st)" in out, out)
            assertTrue("ModporterLegacyWorldCompat.getSkullRotation(skull)" in out, out)
            assertTrue("ModporterLegacyWorldCompat.setSkullRotation(skull, skRot)" in out, out)
            assertTrue("BlockFlags.NO_RERENDER" in out, out)
            assertTrue("Material.TALL_PLANTS" in out, out)
            assertTrue("(((w) instanceof net.minecraft.world.server.ServerWorld) ? ((net.minecraft.world.server.ServerWorld) (w)).getSeed() : 0L)" in out, out)
            assertTrue("(!w.hasNoCollisions(bb))" in out, out)
            assertTrue("ModporterLegacyWorldCompat.getEntityClassFromName(\"minecraft:zombie\")" in out, out)
            assertTrue("ModporterLegacyWorldCompat.getLegacyChunkGenerator(" in out, out)
            assertTrue("ModporterLegacyWorldCompat.setSpawnerEntityId(" in out, out)
            assertTrue("spawner.write(new CompoundNBT())" in out, out)
            assertTrue("new net.minecraft.particles.BlockParticleData(net.minecraft.particles.ParticleTypes.BLOCK" in out, out)
            assertTrue("0.2D, 0.3D, 0.4D" in out, out)
            assertTrue("getPointOfView().ordinal() == 2" in out, out)
            assertTrue("ModporterLegacyModels.preDrawVertexElement(" in out, out)
            assertTrue("ModporterLegacyModels.createLegacyParticle(" in out, out)
            assertTrue("DaggerWeapon(net.minecraft.item.IItemTier mat)" in out, out)
            assertTrue("getUseAction(ItemStack s)" in out, out)
            assertTrue("this.getUseDuration(st)" in out, out)
            assertTrue("Multimap<net.minecraft.entity.ai.attributes.Attribute, net.minecraft.entity.ai.attributes.AttributeModifier>" in out, out)
            assertTrue("class DyableChest extends net.minecraft.item.DyeableArmorItem" in out, out)
            assertTrue("net.minecraft.item.ArmorMaterial.DIAMOND" in out, out)
            assertFalse("@Override" in out.substringBefore("public boolean hasOverlay").takeLast(40), out)
            assertFalse("@Override" in out.substringBefore("public String getSlotTexture").takeLast(40), out)
            assertTrue("public CustomGoalTasks(IProfiler p)" in out || "public CustomGoalTasks(net.minecraft.profiler.IProfiler p)" in out, out)
            assertTrue("public void triggerSpell()" in out, out)
            assertTrue("seg.tick();" in out, out)
            assertTrue("ent.getPosX()" in out, out)
            assertTrue("public void move(MoverType t, net.minecraft.util.math.vector.Vector3d modporterMoveVec)" in out, out)

            val regOut = Files.readString(srcDir.resolve("ModporterModBusRegistrations.java"))
            assertFalse("BoltPart" in regOut, regOut)
            val atOut = Files.readString(resDir.resolve("accesstransformer.cfg"))
            assertTrue("public-f net.minecraft.item.Item ister" in atOut, atOut)
        } finally {
            projectDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `rewrites Batch 6 generic entity AI bounds chunk storage render transforms and armor switch preservation`() {
        val projectDir = Files.createTempDirectory(this.temp, "modporter-forge1122-batch6")
        try {
            val srcDir = projectDir.resolve("src/main/java/com/example/keep")
            Files.createDirectories(srcDir)
            Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                buildscript { repositories { mavenCentral() } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                version = "1.0.0"
                group = "com.example.keep"
                archivesBaseName = "keep"
                minecraft { version = "1.12.2-14.23.5.2860"; runDir = "run"; mappings = "snapshot_20171003" }
                """.trimIndent(),
            )
            Files.writeString(
                srcDir.resolve("KeepMod.java"),
                """
                package com.example.keep;
                import java.util.Properties;
                import net.minecraft.block.Block;
                import net.minecraft.block.BlockLever;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.renderer.entity.RenderManager;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityLiving;
                import net.minecraft.entity.ai.EntityAIBase;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemArmor;
                import net.minecraft.item.ItemStack;
                import net.minecraft.nbt.NBTBase;
                import net.minecraft.nbt.NBTTagCompound;
                import net.minecraft.nbt.NBTTagList;
                import net.minecraft.nbt.NBTSizeTracker;
                import net.minecraft.resources.IResource;
                import net.minecraft.server.management.PlayerList;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.math.AxisAlignedBB;
                import net.minecraft.util.math.BlockPos;
                import net.minecraft.world.World;
                import net.minecraft.world.chunk.Chunk;
                import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
                import net.minecraft.world.gen.structure.template.PlacementSettings;
                import net.minecraft.world.storage.loot.LootTableList;
                import net.minecraftforge.fluids.FluidStack;
                import net.minecraftforge.fml.common.Mod;

                @Mod(modid = "keepmod", name = "Keep", version = "1.0.0")
                public class KeepMod {
                    public static class CustomBlockAccess {
                        public IBlockState getBlockState(int x, int y, int z) { return null; }
                    }
                    public static class BaseMob extends EntityLiving {
                        public BaseMob(World w) { super(w); }
                        @Override public void setInWeb() {}
                        @Override public boolean isNonBoss() { return true; }
                        @Override public net.minecraft.util.math.Vec3d getPositionEyes(float pt) { return super.getPositionEyes(pt); }
                        public double localShadowedMotion() {
                            double motionX, motionZ;
                            motionX = 1.0;
                            motionZ = 2.0;
                            return motionX + motionZ;
                        }
                    }
                    public abstract static class GenericAi<T extends BaseMob> extends EntityAIBase {
                        protected final T entity;
                        protected GenericAi(T e) { this.entity = e; }
                    }
                    public static class AttackAi extends GenericAi<BaseMob> {
                        public AttackAi(BaseMob e) { super(e); }
                        @Override public boolean shouldExecute() {
                            this.entity.getLookHelper();
                            boolean bossFlag = this.entity.isNonBoss();
                            return bossFlag && this.entity.posY > 0;
                        }
                    }
                    public static class PropsItem extends Item {
                        private final Properties cfg = new Properties();
                        @Override public String getItemStackDisplayName(ItemStack s) { return super.getItemStackDisplayName(s) + "!"; }
                    }
                    public static class SwitchArmorItem extends Item {
                        private ItemArmor.ArmorMaterial armor;
                        public SwitchArmorItem(ItemArmor.ArmorMaterial armor) { this.armor = armor; }
                        public int tierId() {
                            switch (this.armor) {
                                case DIAMOND: return 4;
                                default: return 0;
                            }
                        }
                    }
                    public static void helpers(World w, Chunk chunk, Block b, Entity e, BlockPos pos, IBlockState st, PlacementSettings ps, IResource res, NBTTagList list1, NBTTagList list2, FluidStack fs, PlayerList plist, CustomBlockAccess cba) throws Exception {
                        int y = chunk.getHeightValue(pos.getX(), pos.getZ());
                        int[] hm = chunk.getHeightMap();
                        int wy = w.getHeight(pos.getX(), pos.getZ());
                        Object tab = b.getCreativeTab();
                        boolean sp = st.canEntitySpawn(e);
                        ps.setIntegrity(0.5F);
                        RenderManager rm = Minecraft.getMinecraft().getRenderManager();
                        float yaw = rm.playerViewY;
                        ExtendedBlockStorage sec = null;
                        double d2 = pos.getDistanceSq(0, 0, 0);
                        double d3 = e.getPosition().getDistance(0, 0, 0);
                        Block fb = fs.getFluid().getBlock();
                        Object srv = plist.getServerInstance();
                        IBlockState cs = cba.getBlockState(0, 1, 2);
                        boolean nb = e.isNonBoss();
                        net.minecraft.pathfinding.WalkNodeProcessor wnp = new net.minecraft.pathfinding.WalkNodeProcessor() {
                            public net.minecraft.pathfinding.PathNodeType step(net.minecraft.world.IBlockAccess a, int x, int y0, int z) { return this.getPathNodeType(a, x, y0, z); }
                        };
                        AxisAlignedBB bb = Block.NULL_AABB;
                        Object loot = LootTableList.CHESTS_VILLAGE_BLACKSMITH;
                        list2.forEach(list1::appendTag);
                        NBTBase nbt = NBTTagCompound.readNBT((byte) 10, "", null, 0, NBTSizeTracker.INFINITE);
                        b.onBlockAdded(w, pos, st);
                        boolean ok = b.canPlaceBlockOnSide(w, pos, EnumFacing.UP);
                        Minecraft.getMinecraft().metadataSerializer.registerMetadataSectionType(null, null);
                        Object md = res.getMetadata("custom");
                        java.util.function.Consumer<BlockPos.Mutable> mutAct = p -> {};
                        for (BlockPos.Mutable p : BlockPos.getAllInBoxMutable(pos, pos)) { mutAct.accept(p); }
                    }
                }
                """.trimIndent(),
            )

            assertTrue(Forge1122To1165GradleBuildPass(null).apply(projectDir).errors.isEmpty())
            assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(projectDir).errors.isEmpty())
            val res = Forge1122To1165TypedApiPass(null).apply(projectDir)
            assertTrue(res.errors.isEmpty(), res.errors.joinToString())

            val out = Files.readString(srcDir.resolve("KeepMod.java"))
            assertTrue("this.entity.getLookController();" in out, out)
            assertTrue("boolean bossFlag = this.entity.isNonBoss();" in out, out)
            assertTrue("return motionX + motionZ;" in out, out)
            assertTrue("motionX = 1.0;" in out, out)
            assertTrue("this.entity.getPosY() > 0" in out, out)
            assertTrue("private final java.util.Properties cfg = new java.util.Properties();" in out, out)
            assertTrue("public ITextComponent getDisplayName(ItemStack s)" in out || "public net.minecraft.util.text.ITextComponent getDisplayName(ItemStack s)" in out, out)
            assertTrue("new net.minecraft.util.text.StringTextComponent(" in out, out)
            assertTrue("private net.minecraft.item.ArmorMaterial armor;" in out, out)
            assertTrue("chunk.getTopBlockY(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE" in out, out)
            assertTrue("ModporterLegacyWorldCompat.getChunkHeightMap(chunk)" in out, out)
            assertTrue("w.getHeight(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE" in out, out)
            assertTrue("ModporterModBusRegistrations.getBlockCreativeTab(b)" in out, out)
            assertTrue("ModporterLegacyWorldCompat.canEntitySpawn(st, e)" in out, out)
            assertTrue("new net.minecraft.world.gen.feature.template.IntegrityProcessor(0.5F)" in out, out)
            assertTrue("rm.info.getYaw()" in out, out)
            assertTrue("ModporterLegacyWorldCompat.ExtendedBlockStorage sec = null;" in out, out)
            assertTrue("pos.distanceSq(0, 0, 0, false)" in out, out)
            assertTrue("Math.sqrt(e.getPosition().distanceSq(0, 0, 0, false))" in out, out)
            assertTrue("fs.getFluid().getDefaultState().getBlockState().getBlock()" in out, out)
            assertTrue("plist.getServer()" in out, out)
            assertTrue("cba.getBlockState(0, 1, 2)" in out, out)
            assertTrue("instanceof net.minecraft.entity.boss.WitherEntity" in out, out)
            assertTrue("public Vector3d getPositionEyes(float pt)" in out || "public net.minecraft.util.math.vector.Vector3d getPositionEyes(float pt)" in out, out)
            assertTrue("super.getEyePosition(pt)" in out, out)
            assertTrue("this.getFloorNodeType(a, x, y0, z)" in out, out)
            assertTrue("((net.minecraft.util.math.AxisAlignedBB) null)" in out, out)
            assertTrue("CHESTS_VILLAGE_VILLAGE_WEAPONSMITH" in out, out)
            assertTrue("list1::add" in out, out)
            assertTrue("ModporterLegacyWorldCompat.readNBTById(" in out, out)
            assertTrue("st.onBlockAdded(w, pos, net.minecraft.block.Blocks.AIR.getDefaultState(), false)" in out, out)
            assertTrue("b.getDefaultState().isValidPosition(w, pos)" in out, out)
            assertTrue("ModporterLegacyModels.METADATA_SERIALIZER" in out, out)
            assertTrue("ModporterLegacyModels.getMetadataSection(res, \"custom\")" in out, out)
            assertTrue("BlockPos.Mutable p = (net.minecraft.util.math.BlockPos.Mutable)" in out, out)
        } finally {
            projectDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `mcmod info requiredMods dependencies dependants and unimported legacy coremod downgrades`() {
        val project = temp.resolve("mod-deps")
        Files.createDirectories(project.resolve("src/main/java/com/example/depmixed"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("gradle.properties"),
            "extra_coremods=org.example.bytecore.asm.ByteCorePlugin\n",
        )
        Files.writeString(
            project.resolve("build.gradle"),
            """
            minecraft {
                runs {
                    client {
                        property 'fml.coreMods.load', "${'$'}{extra_coremods},org.example.apilib.core.ApiLibPlugin"
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """
            [
              {
                "modid": "depmixed",
                "name": "Dep Mixed",
                "version": "1.0.0",
                "requiredMods": [
                  "forge@[14.23.5.2817,)",
                  "apilib@[1.2,)",
                  "bytecore@[1.0.1,)"
                ],
                "dependencies": ["optlib", "aftermod@[2.0,)"],
                "dependants": ["downstream"]
              }
            ]
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/depmixed/DepMixedMod.java"),
            """
            package com.example.depmixed;
            import net.minecraftforge.fml.common.Mod;
            import org.example.apilib.ApiEntry;
            @Mod(modid = "depmixed", version = "1.0.0")
            public class DepMixedMod {
                public static void touch() { ApiEntry.ping(); }
            }
            """.trimIndent(),
        )

        val result = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val toml = Files.readString(project.resolve("src/main/resources/META-INF/mods.toml"))
        assertTrue(
            """
            [[dependencies.depmixed]]
            modId="apilib"
            mandatory=true
            versionRange="[1.2,)"
            ordering="AFTER"
            side="BOTH"
            """.trimIndent().replace("\r\n", "\n") in toml.replace("\r\n", "\n"),
            toml,
        )
        assertTrue(
            """
            [[dependencies.depmixed]]
            modId="bytecore"
            mandatory=false
            versionRange="[1.0.1,)"
            ordering="AFTER"
            side="BOTH"
            """.trimIndent().replace("\r\n", "\n") in toml.replace("\r\n", "\n"),
            toml,
        )
        assertTrue(
            """
            [[dependencies.depmixed]]
            modId="optlib"
            mandatory=false
            versionRange="[0,)"
            ordering="AFTER"
            side="BOTH"
            """.trimIndent().replace("\r\n", "\n") in toml.replace("\r\n", "\n"),
            toml,
        )
        assertTrue(
            """
            [[dependencies.depmixed]]
            modId="aftermod"
            mandatory=false
            versionRange="[2.0,)"
            ordering="AFTER"
            side="BOTH"
            """.trimIndent().replace("\r\n", "\n") in toml.replace("\r\n", "\n"),
            toml,
        )
        assertTrue(
            """
            [[dependencies.depmixed]]
            modId="downstream"
            mandatory=false
            versionRange="[0,)"
            ordering="BEFORE"
            side="BOTH"
            """.trimIndent().replace("\r\n", "\n") in toml.replace("\r\n", "\n"),
            toml,
        )
    }

    @Test
    fun `splits mixed bus EventBusSubscriber, sanitizes TileEntity RL, discovers multi-tier entity attributes, and keeps getLocalizedName dist safe`() {
        val project = temp.resolve("mod-runtime-fixes")
        Files.createDirectories(project.resolve("src/main/java/com/example/rtdemo/entity"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"rtdemo","name":"RT Demo","version":"1.0.0"}]""",
        )
        Files.createDirectories(project.resolve("src/main/resources/assets/rtdemo/loot_tables/entities"))
        Files.writeString(
            project.resolve("src/main/resources/assets/rtdemo/loot_tables/entities/mob.json"),
            """
            {
              "pools": [{
                "rolls": 1,
                "entries": [
                  {
                    "type": "item",
                    "name": "minecraft:dye",
                    "functions": [
                      {"function": "set_count", "count": {"min": 1, "max": 3}},
                      {"function": "set_data", "data": 4}
                    ]
                  },
                  {"type": "item", "name": "minecraft:deadbush"},
                  {"type": "item", "name": "minecraft:slime"}
                ]
              }]
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/rtdemo/RtMod.java"),
            """
            package com.example.rtdemo;
            import net.minecraft.block.Block;
            import net.minecraft.item.Item;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.event.world.BlockEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            @Mod(modid = RtMod.MODID, version = "1.0.0")
            @Mod.EventBusSubscriber
            public class RtMod {
                public static final String MODID = "rtdemo";
                @SubscribeEvent
                public static void registerBlocks(RegistryEvent.Register<Block> e) {
                    GameRegistry.registerTileEntity(RtTile.class, new ResourceLocation(MODID, "RtTileUpper"));
                }
                @SubscribeEvent
                public static void onPlace(BlockEvent.EntityPlaceEvent e) {}
                public static String localized(Block b) { return b.getLocalizedName(); }
                @Mod.EventBusSubscriber
                private static class PrivateSubscriber {
                    @SubscribeEvent
                    public static void onBlockPlace(BlockEvent.EntityPlaceEvent e) {}
                }
                public static class RtTile extends net.minecraft.tileentity.TileEntity {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/rtdemo/entity/AbstractBaseMob.java"),
            """
            package com.example.rtdemo.entity;
            import net.minecraft.entity.EntityCreature;
            import net.minecraft.entity.SharedMonsterAttributes;
            import net.minecraft.world.World;
            public abstract class AbstractBaseMob extends EntityCreature {
                public AbstractBaseMob(World w) {
                    super(w);
                    this.setSize(this.getW(), this.getH());
                }
                public float getW() { return 0.7F; }
                public float getH() { return 1.9F; }
                public double getBaseHp() { return 42.0D; }
                @Override
                protected void applyEntityAttributes() {
                    super.applyEntityAttributes();
                    this.getAttributeMap().registerAttribute(SharedMonsterAttributes.ATTACK_DAMAGE);
                    this.getEntityAttribute(SharedMonsterAttributes.MOVEMENT_SPEED).setBaseValue(0.25D);
                    this.getEntityAttribute(SharedMonsterAttributes.MAX_HEALTH).setBaseValue(this.getBaseHp());
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/rtdemo/entity/ConcreteSubMob.java"),
            """
            package com.example.rtdemo.entity;
            import net.minecraft.world.World;
            public class ConcreteSubMob extends AbstractBaseMob {
                public ConcreteSubMob(World w) {
                    super(w);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/rtdemo/entity/DynamicSizeCapable.java"),
            """
            package com.example.rtdemo.entity;
            import meldexun.reflectionutil.ReflectionMethod;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.IEntityOwnable;
            public interface DynamicSizeCapable {
                ReflectionMethod<Void> METHOD_SET_SIZE = new ReflectionMethod<>(Entity.class, "func_70105_a", "setSize", Float.TYPE, Float.TYPE);
                default void resizeDynamic(float w, float h) {
                    if (this instanceof Entity) {
                        METHOD_SET_SIZE.invoke(this, w, h);
                    }
                }
                static Entity ownerOf(Object e) {
                    if (e instanceof IEntityOwnable) {
                        return ((IEntityOwnable) e).getOwner();
                    }
                    return null;
                }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(project.resolve("src/main/java/com/example/rtdemo/RtMod.java"))
        assertTrue("@Mod.EventBusSubscriber(modid = \"rtdemo\")" in modOut, modOut)
        assertTrue("public static final class ModporterModBusSubscriber" in modOut, modOut)
        assertTrue("Bus.MOD)" in modOut, modOut)
        assertTrue("RtMod.registerBlocks(event);" in modOut, modOut)
        assertTrue("public static class PrivateSubscriber" in modOut, modOut)
        assertTrue("new net.minecraft.util.text.TranslationTextComponent(b.getTranslationKey()).getString()" in modOut, modOut)
        assertFalse("getTranslatedName()" in modOut, modOut)

        val baseOut = Files.readString(project.resolve("src/main/java/com/example/rtdemo/entity/AbstractBaseMob.java"))
        assertTrue("createAttributes()" in baseOut, baseOut)
        assertTrue(".createMutableAttribute(net.minecraft.entity.ai.attributes.Attributes.ATTACK_DAMAGE)" in baseOut, baseOut)
        assertTrue(".createMutableAttribute(net.minecraft.entity.ai.attributes.Attributes.MOVEMENT_SPEED, 0.25D)" in baseOut, baseOut)

        val regPath = project.resolve("src/main/java/com/example/rtdemo/ModporterModBusRegistrations.java")
        assertTrue(Files.isRegularFile(regPath), "ModporterModBusRegistrations should be emitted")
        val regOut = Files.readString(regPath)
        assertTrue("safeRl(com.example.rtdemo.RtMod.MODID, \"RtTileUpper\")" in regOut, regOut)
        assertTrue("ConcreteSubMob.class" in regOut, regOut)
        assertTrue("ConcreteSubMob.createAttributes().create()" in regOut, regOut)
        assertFalse("this.getW()" in regOut, regOut)

        val sizeOut = Files.readString(project.resolve("src/main/java/com/example/rtdemo/entity/DynamicSizeCapable.java"))
        assertTrue("ModporterLegacyWorldCompat.setEntitySize(this, (float) (w), (float) (h))" in sizeOut, sizeOut)
        assertTrue("ModporterLegacyWorldCompat.getOwner(e)" in sizeOut, sizeOut)
        assertFalse("METHOD_SET_SIZE" in sizeOut, sizeOut)
        assertFalse("ReflectionMethod" in sizeOut, sizeOut)
        val compatOut = Files.readString(project.resolve("src/main/java/com/example/rtdemo/ModporterLegacyWorldCompat.java"))
        assertTrue("public static void setEntitySize(" in compatOut, compatOut)
        assertTrue("public static Entity getOwner(" in compatOut, compatOut)

        val resResult = Forge1122To1165ResourcesAndDatapackPass(null).apply(project)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())
        val lootOut = Files.readString(project.resolve("src/main/resources/data/rtdemo/loot_tables/entities/mob.json"))
        assertTrue("minecraft:lapis_lazuli" in lootOut, lootOut)
        assertTrue("minecraft:dead_bush" in lootOut, lootOut)
        assertTrue("minecraft:slime_block" in lootOut, lootOut)
        assertFalse("set_data" in lootOut, lootOut)
    }

    @Test
    fun `rewrites Entity setDead and isDead writes to remove(true) and remove(boolean) override`() {
        val project = temp.resolve("entity-set-dead")
        Files.createDirectories(project.resolve("src/main/java/com/example/deadtest"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "deadtest", "name": "DeadTest", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/deadtest/DeadTestMod.java"),
            """
            package com.example.deadtest;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "deadtest", name = "DeadTest", version = "1.0.0")
            public class DeadTestMod {}
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/deadtest/SampleMob.java"),
            """
            package com.example.deadtest;
            import net.minecraft.entity.monster.EntityMob;
            import net.minecraft.world.World;
            public class SampleMob extends EntityMob {
                public boolean cleaned;
                public SampleMob(World worldIn) { super(worldIn); }
                @Override
                public void onEntityUpdate() {
                    if (this.ticksExisted > 5) {
                        this.setDead();
                        return;
                    }
                    if (this.ticksExisted < 0) {
                        this.isDead = true;
                        return;
                    }
                    super.onEntityUpdate();
                }
                @Override
                public void setDead() {
                    this.cleaned = true;
                    super.setDead();
                }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val mobOut = Files.readString(project.resolve("src/main/java/com/example/deadtest/SampleMob.java"))
        assertTrue("public void baseTick()" in mobOut, mobOut)
        assertTrue("this.remove(true);" in mobOut, mobOut)
        assertFalse("this.remove();" in mobOut, mobOut)
        assertTrue("public void remove(boolean modporterKeepData)" in mobOut, mobOut)
        assertTrue("if (!this.removed)" in mobOut, mobOut)
        assertTrue("super.remove(modporterKeepData);" in mobOut, mobOut)
    }

    @Test
    fun `preserves vanilla subclass MutableAttribute base factories for applyEntityAttributes and default attribute registration`() {
        val project = temp.resolve("vanilla-attr-base")
        Files.createDirectories(project.resolve("src/main/java/com/example/parrotmod"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "parrotmod", "name": "ParrotMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/parrotmod/ParrotMod.java"),
            """
            package com.example.parrotmod;
            import net.minecraft.entity.Entity;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.registry.EntityRegistry;
            @Mod(modid = "parrotmod", name = "ParrotMod", version = "1.0.0")
            public class ParrotMod {
                public static void registerEntities() {
                    EntityRegistry.registerModEntity(new ResourceLocation("parrotmod", "custom_parrot"), CustomParrot.class, "custom_parrot", 1, ParrotMod.class, 64, 3, true);
                    EntityRegistry.registerModEntity(new ResourceLocation("parrotmod", "plain_parrot"), PlainParrot.class, "plain_parrot", 2, ParrotMod.class, 64, 3, true);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/parrotmod/CustomParrot.java"),
            """
            package com.example.parrotmod;
            import net.minecraft.entity.SharedMonsterAttributes;
            import net.minecraft.entity.passive.EntityParrot;
            import net.minecraft.world.World;
            public class CustomParrot extends EntityParrot {
                public CustomParrot(World worldIn) { super(worldIn); }
                @Override
                protected void applyEntityAttributes() {
                    super.applyEntityAttributes();
                    this.getEntityAttribute(SharedMonsterAttributes.MAX_HEALTH).setBaseValue(40.0D);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/parrotmod/PlainParrot.java"),
            """
            package com.example.parrotmod;
            import net.minecraft.entity.passive.EntityParrot;
            import net.minecraft.world.World;
            public class PlainParrot extends EntityParrot {
                public PlainParrot(World worldIn) { super(worldIn); }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val customOut = Files.readString(project.resolve("src/main/java/com/example/parrotmod/CustomParrot.java"))
        assertTrue("net.minecraft.entity.passive.ParrotEntity.func_234213_eS_().createMutableAttribute(net.minecraft.entity.ai.attributes.Attributes.MAX_HEALTH, 40.0D)" in customOut, customOut)

        val regOut = Files.readString(project.resolve("src/main/java/com/example/parrotmod/ModporterModBusRegistrations.java"))
        assertTrue("CustomParrot.createAttributes().create()" in regOut, regOut)
        assertTrue("net.minecraft.entity.passive.ParrotEntity.func_234213_eS_().create()" in regOut, regOut)
    }

    @Test
    fun `wraps super getAttributeModifiers calls in mutable HashMultimap copy`() {
        val project = temp.resolve("mutable-item-multimap")
        Files.createDirectories(project.resolve("src/main/java/com/example/attrweapon"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "attrweapon", "name": "AttrWeapon", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/attrweapon/AttrWeaponMod.java"),
            """
            package com.example.attrweapon;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "attrweapon", name = "AttrWeapon", version = "1.0.0")
            public class AttrWeaponMod {}
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/attrweapon/CustomSword.java"),
            """
            package com.example.attrweapon;
            import com.google.common.collect.Multimap;
            import java.util.UUID;
            import net.minecraft.entity.SharedMonsterAttributes;
            import net.minecraft.entity.ai.attributes.AttributeModifier;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.ItemSword;
            public class CustomSword extends ItemSword {
                private static final UUID EXTRA_SPEED = UUID.fromString("3915fbe7-e8ed-4032-9b18-749c96a37173");
                public CustomSword(ToolMaterial material) { super(material); }
                @Override
                public Multimap<String, AttributeModifier> getAttributeModifiers(EntityEquipmentSlot slot, ItemStack stack) {
                    Multimap<String, AttributeModifier> modifiers = super.getAttributeModifiers(slot, stack);
                    if (slot == EntityEquipmentSlot.MAINHAND) {
                        modifiers.put(SharedMonsterAttributes.MOVEMENT_SPEED.getName(), new AttributeModifier(EXTRA_SPEED, "Boost", 0.1D, 2));
                    }
                    return modifiers;
                }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val swordOut = Files.readString(project.resolve("src/main/java/com/example/attrweapon/CustomSword.java"))
        assertTrue("com.google.common.collect.HashMultimap.create(super.getAttributeModifiers(slot, stack))" in swordOut, swordOut)
        assertTrue("modifiers.put(net.minecraft.entity.ai.attributes.Attributes.MOVEMENT_SPEED," in swordOut || "modifiers.put(Attributes.MOVEMENT_SPEED," in swordOut, swordOut)
    }

    @Test
    fun `guards client GL resource initialization on non-render threads without touching ModelRegistryEvent or common classes`() {
        val project = temp.resolve("gl-render-guard")
        Files.createDirectories(project.resolve("src/main/java/com/example/glmod/client"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "glmod", "name": "GlMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/glmod/GlMod.java"),
            """
            package com.example.glmod;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "glmod", name = "GlMod", version = "1.0.0")
            public class GlMod {
                public static void glCreateProgram() {}
                public static void commonInit() { glCreateProgram(); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/glmod/client/CustomShader.java"),
            """
            package com.example.glmod.client;
            import org.lwjgl.opengl.GL20;
            public class CustomShader {
                private final int program = GL20.glCreateProgram();
                public static class Builder {
                    public CustomShader build() { return new CustomShader(); }
                }
                public void cleanup() { GL20.glDeleteProgram(program); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/glmod/client/ClientInit.java"),
            """
            package com.example.glmod.client;
            import net.minecraftforge.client.event.ModelRegistryEvent;
            import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import net.minecraftforge.fml.relauncher.Side;
            import org.lwjgl.opengl.GL20;
            @EventBusSubscriber(value = Side.CLIENT, modid = "glmod")
            public class ClientInit {
                private static CustomShader shader;
                @SubscribeEvent
                public static void registerModels(ModelRegistryEvent event) { init(); }
                @SubscribeEvent
                public static void onStitch(net.minecraftforge.client.event.TextureStitchEvent.Pre event) {
                    net.minecraft.client.renderer.texture.TextureMap map = event.getMap();
                    map.registerSprite(new net.minecraft.util.ResourceLocation("glmod", "items/slot"));
                }
                public static void init() {
                    shader = new CustomShader.Builder().build();
                    GL20.glUseProgram(0);
                }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val shaderOut = Files.readString(project.resolve("src/main/java/com/example/glmod/client/CustomShader.java"))
        assertTrue("RenderSystem.recordRenderCall(() -> this.cleanup())" in shaderOut, shaderOut)

        val clientOut = Files.readString(project.resolve("src/main/java/com/example/glmod/client/ClientInit.java"))
        assertTrue("if (!com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread())" in clientOut, clientOut)
        assertTrue("RenderSystem.recordRenderCall(() -> init())" in clientOut, clientOut)
        assertFalse("recordRenderCall(() -> registerModels" in clientOut, clientOut)
        assertTrue("event.addSprite(" in clientOut, clientOut)
        assertFalse("registerSprite(" in clientOut, clientOut)

        val commonOut = Files.readString(project.resolve("src/main/java/com/example/glmod/GlMod.java"))
        assertFalse("RenderSystem" in commonOut, commonOut)
    }

    @Test
    fun `routes world spawnEntity through ModporterLegacyWorldCompat and keeps super spawnEntity as addEntity`() {
        val project = temp.resolve("spawn-entity-compat")
        Files.createDirectories(project.resolve("src/main/java/com/example/spawnmod"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "spawnmod", "name": "SpawnMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/spawnmod/SpawnMod.java"),
            """
            package com.example.spawnmod;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "spawnmod", name = "SpawnMod", version = "1.0.0")
            public class SpawnMod {}
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/spawnmod/MultiBoss.java"),
            """
            package com.example.spawnmod;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.IEntityMultiPart;
            import net.minecraft.entity.MultiPartEntityPart;
            import net.minecraft.entity.monster.EntityMob;
            import net.minecraft.util.DamageSource;
            import net.minecraft.world.World;
            public class MultiBoss extends EntityMob implements IEntityMultiPart {
                private final MultiPartEntityPart part;
                public MultiBoss(World worldIn) {
                    super(worldIn);
                    this.part = new MultiPartEntityPart(this, "head", 1.0F, 1.0F);
                    this.world.spawnEntity(this.part);
                }
                @Override public World getWorld() { return this.world; }
                @Override public boolean attackEntityFromPart(MultiPartEntityPart p, DamageSource src, float amt) { return false; }
                @Override public Entity[] getParts() { return new Entity[] { this.part }; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/spawnmod/CustomWorld.java"),
            """
            package com.example.spawnmod;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            public abstract class CustomWorld extends World {
                protected CustomWorld() { super(null, null, null, null, false); }
                @Override
                public boolean spawnEntity(Entity entityIn) {
                    return super.spawnEntity(entityIn);
                }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val bossOut = Files.readString(project.resolve("src/main/java/com/example/spawnmod/MultiBoss.java"))
        assertTrue("com.example.spawnmod.ModporterLegacyWorldCompat.spawnEntity(this.world, this.part)" in bossOut, bossOut)

        val compatOut = Files.readString(project.resolve("src/main/java/com/example/spawnmod/ModporterLegacyWorldCompat.java"))
        assertTrue("instanceof net.minecraftforge.entity.PartEntity" in compatOut, compatOut)
        assertTrue("getChunkNow" in compatOut, compatOut)
        assertTrue("chunkExists" in compatOut, compatOut)
        assertTrue("TickDelayedTask" in compatOut, compatOut)

        val worldOut = Files.readString(project.resolve("src/main/java/com/example/spawnmod/CustomWorld.java"))
        assertTrue("super.addEntity(entityIn)" in worldOut, worldOut)
        assertFalse("ModporterLegacyWorldCompat.spawnEntity(super" in worldOut, worldOut)
    }

    @Test
    fun `lowercases ResourceLocation asset subdirs case-safely preserves custom dirs keeps setCustomStateMapper and normalizes sprite paths`() {
        val project = temp.resolve("client-model-and-case-resources")
        Files.createDirectories(project.resolve("src/main/java/com/example/modelcase"))
        Files.createDirectories(project.resolve("src/main/resources/assets/modelcase/models/item/SubDir"))
        Files.createDirectories(project.resolve("src/main/resources/assets/modelcase/customData"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "modelcase", "name": "ModelCase", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/resources/assets/modelcase/models/item/SubDir/Item_OLD.json"),
            """{"parent": "item/generated"}""",
        )
        Files.writeString(
            project.resolve("src/main/resources/assets/modelcase/customData/ConfigPreset.properties"),
            """key=value""",
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/modelcase/ClientHooks.java"),
            """
            package com.example.modelcase;
            import java.util.Collections;
            import net.minecraft.block.Block;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.client.event.ModelRegistryEvent;
            import net.minecraftforge.client.event.TextureStitchEvent;
            import net.minecraftforge.client.model.ModelLoader;
            import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import net.minecraftforge.fml.relauncher.Side;
            @EventBusSubscriber(value = Side.CLIENT, modid = "modelcase")
            public class ClientHooks {
                public static final ResourceLocation TEX = new ResourceLocation("textures/items/ender_eye.png");
                @SubscribeEvent
                public static void registerModels(ModelRegistryEvent event) {
                    Block b = null;
                    ModelLoader.setCustomStateMapper(b, s -> Collections.emptyMap());
                }
                @SubscribeEvent
                public static void stitch(TextureStitchEvent.Pre event) {
                    event.getMap().registerSprite(new ResourceLocation("modelcase", "items/slot_icon"));
                }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        val resResult = Forge1122To1165ResourcesAndDatapackPass().apply(project)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())

        val loweredModel = project.resolve("src/main/resources/assets/modelcase/models/item/subdir/item_old.json")
        assertTrue(Files.isRegularFile(loweredModel))
        assertTrue(loweredModel.toRealPath().toString().replace('\\', '/').endsWith("models/item/subdir/item_old.json"))
        val customPreset = project.resolve("src/main/resources/assets/modelcase/customData/ConfigPreset.properties")
        assertTrue(Files.isRegularFile(customPreset))
        assertTrue(customPreset.toRealPath().toString().replace('\\', '/').endsWith("customData/ConfigPreset.properties"))

        val hooksOut = Files.readString(project.resolve("src/main/java/com/example/modelcase/ClientHooks.java"))
        assertTrue("new ResourceLocation(\"textures/item/ender_eye.png\")" in hooksOut, hooksOut)
        assertTrue("ModporterLegacyModels.setCustomStateMapper(b," in hooksOut, hooksOut)
        assertTrue("event.addSprite(com.example.modelcase.modporter_bootstrap.ModporterLegacyModels.normalizeSpriteLocation(" in hooksOut, hooksOut)

        val modelsOut = Files.readString(project.resolve("src/main/java/com/example/modelcase/modporter_bootstrap/ModporterLegacyModels.java"))
        assertTrue("STATE_MAPPERS" in modelsOut, modelsOut)
        assertTrue("emptyBuiltInBakedModel" in modelsOut, modelsOut)
        assertTrue("normalizeSpriteLocation" in modelsOut, modelsOut)
        assertTrue("EventPriority.LOWEST" in modelsOut, modelsOut)
    }

    @Test
    fun `guards pre-setup capabilities in addInformation and getCapability and renames BlockTNT explode blockstate property`() {
        val project = temp.resolve("tnt-and-tooltip-cap-guard")
        Files.createDirectories(project.resolve("src/main/java/com/example/capguard"))
        Files.createDirectories(project.resolve("src/main/resources/assets/capguard/blockstates"))
        Files.createDirectories(project.resolve("src/main/resources/assets/capguard/models/block"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "capguard", "name": "CapGuard", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/capguard/CapGuardMod.java"),
            """
            package com.example.capguard;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "capguard", name = "CapGuard", version = "1.0.0")
            public class CapGuardMod {}
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/capguard/BadgeItem.java"),
            """
            package com.example.capguard;
            import java.util.List;
            import javax.annotation.Nullable;
            import net.minecraft.client.util.ITooltipFlag;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.world.World;
            import net.minecraftforge.items.CapabilityItemHandler;
            import net.minecraftforge.items.IItemHandler;
            public class BadgeItem extends Item {
                @Override
                public void addInformation(ItemStack stack, @Nullable World worldIn, List<String> tooltip, ITooltipFlag flagIn) {
                    IItemHandler cap = stack.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, null);
                    tooltip.add("slots=" + cap.getSlots());
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/capguard/BasicProvider.java"),
            """
            package com.example.capguard;
            import net.minecraft.util.EnumFacing;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.capabilities.ICapabilityProvider;
            public class BasicProvider<C> implements ICapabilityProvider {
                private final Capability<C> cap;
                private final C inst;
                public BasicProvider(Capability<C> cap, C inst) { this.cap = cap; this.inst = inst; }
                @Override public boolean hasCapability(Capability<?> capability, EnumFacing facing) { return capability == this.cap; }
                @Override public <T> T getCapability(Capability<T> capability, EnumFacing facing) { return capability == this.cap ? this.cap.cast(this.inst) : null; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/capguard/CustomTnt.java"),
            """
            package com.example.capguard;
            import net.minecraft.block.BlockTNT;
            public class CustomTnt extends BlockTNT {}
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/resources/assets/capguard/models/block/custom_tnt.json"),
            """{"parent": "block/cube_all"}""",
        )
        Files.writeString(
            project.resolve("src/main/resources/assets/capguard/blockstates/custom_tnt.json"),
            """
            {
              "variants": {
                "explode=true,hidden=false": { "model": "capguard:custom_tnt" },
                "explode=false,hidden=true": { "model": "capguard:custom_tnt" }
              }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        val resResult = Forge1122To1165ResourcesAndDatapackPass().apply(project)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())

        val badgeOut = Files.readString(project.resolve("src/main/java/com/example/capguard/BadgeItem.java"))
        assertTrue("if (CapabilityItemHandler.ITEM_HANDLER_CAPABILITY == null)" in badgeOut, badgeOut)

        val providerOut = Files.readString(project.resolve("src/main/java/com/example/capguard/BasicProvider.java"))
        assertTrue("if (capability == null)" in providerOut, providerOut)
        assertTrue("return net.minecraftforge.common.util.LazyOptional.empty();" in providerOut, providerOut)

        val tntStateOut = Files.readString(project.resolve("src/main/resources/assets/capguard/blockstates/custom_tnt.json"))
        assertTrue("\"unstable=true,hidden=false\"" in tntStateOut, tntStateOut)
        assertTrue("\"unstable=false,hidden=true\"" in tntStateOut, tntStateOut)
        assertFalse("\"explode=" in tntStateOut, tntStateOut)
    }

    @Test
    fun `routes dereferenced TextureManager getTexture through getOrLoadTexture while keeping null checks raw`() {
        val project = temp.resolve("texture-manager-get-or-load")
        Files.createDirectories(project.resolve("src/main/java/com/example/glowtex"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "glowtex", "name": "GlowTex", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/glowtex/GlowTexMod.java"),
            """
            package com.example.glowtex;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "glowtex", name = "GlowTex", version = "1.0.0")
            public class GlowTexMod {}
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/glowtex/EmissiveTex.java"),
            """
            package com.example.glowtex;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.texture.ITextureObject;
            import net.minecraft.client.renderer.texture.SimpleTexture;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.fml.relauncher.Side;
            import net.minecraftforge.fml.relauncher.SideOnly;
            @SideOnly(Side.CLIENT)
            public class EmissiveTex {
                public static void bindOrLoad(ResourceLocation base, ResourceLocation glow) {
                    if (Minecraft.getMinecraft().getRenderManager().renderEngine.getTexture(glow) == null) {
                        Minecraft.getMinecraft().getRenderManager().renderEngine.loadTexture(glow, new SimpleTexture(base));
                    }
                }
                public static int getBaseId(ResourceLocation base) {
                    ITextureObject ito = Minecraft.getMinecraft().renderEngine.getTexture(base);
                    return ito.getGlTextureId();
                }
            }
            """.trimIndent(),
        )

        val bootResult = Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project)
        assertTrue(bootResult.errors.isEmpty(), bootResult.errors.joinToString())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val texOut = Files.readString(project.resolve("src/main/java/com/example/glowtex/EmissiveTex.java"))
        assertTrue("getTexture(glow) == null" in texOut, texOut)
        assertTrue("ModporterLegacyModels.getOrLoadTexture(" in texOut, texOut)
        assertFalse("getOrLoadTexture(Minecraft.getInstance().getRenderManager()" in texOut, texOut)
    }

    @Test
    fun `rewrites ItemBlock super canPlaceBlockOnSide safely and strips Override`(@TempDir project: Path) {
        Files.createDirectories(project.resolve("src/main/java/com/example/oozemod"))
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = "1.0.0"
            group = "com.example.oozemod"
            archivesBaseName = "oozemod"
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/oozemod/OozeMod.java"),
            """
            package com.example.oozemod;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "oozemod", name = "OozeMod", version = "1.0.0")
            public class OozeMod {}
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/java/com/example/oozemod/ItemOozeBlock.java"),
            """
            package com.example.oozemod;
            import net.minecraft.block.Block;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.item.ItemBlock;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public class ItemOozeBlock extends ItemBlock {
                public ItemOozeBlock(Block block) { super(block); }
                @Override
                public boolean canPlaceBlockOnSide(World world, BlockPos pos, EnumFacing side, EntityPlayer player, ItemStack stack) {
                    return super.canPlaceBlockOnSide(world, pos, side, player, stack);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165TypedApiPass(null).apply(project).errors.isEmpty())

        val out = Files.readString(project.resolve("src/main/java/com/example/oozemod/ItemOozeBlock.java"))
        assertFalse("@Override" in out, out)
        assertTrue("this.getBlock().getDefaultState().isValidPosition(world, pos)" in out, out)
    }

    @Test
    fun `queues CapabilityManager registration, preserves lifecycle ordering with enqueueWork, and covers direction and bidirectional packet rewrites`(@TempDir project: Path) {
        val pkgDir = project.resolve("src/main/java/com/example/lifecyclemod")
        Files.createDirectories(pkgDir)
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = "1.0.0"
            group = "com.example.lifecyclemod"
            archivesBaseName = "lifecyclemod"
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("LifecycleMod.java"),
            """
            package com.example.lifecyclemod;
            import io.netty.buffer.ByteBuf;
            import net.minecraft.block.properties.PropertyDirection;
            import net.minecraft.nbt.NBTBase;
            import net.minecraft.util.EnumFacing;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.capabilities.Capability.IStorage;
            import net.minecraftforge.common.capabilities.CapabilityManager;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLLoadCompleteEvent;
            import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.network.NetworkRegistry;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
            import net.minecraftforge.fml.relauncher.Side;

            @Mod(modid = "lifecyclemod", name = "LifecycleMod", version = "1.0.0")
            public class LifecycleMod {
                public static final PropertyDirection FACING = PropertyDirection.create("facing");
                public static final SimpleNetworkWrapper NET = NetworkRegistry.INSTANCE.newSimpleChannel("lifecyclemod");
                public interface ICap {}
                public static class CapImpl implements ICap {}
                public static class CapStorage implements IStorage<ICap> {
                    @Override public NBTBase writeNBT(Capability<ICap> cap, ICap inst, EnumFacing side) { return null; }
                    @Override public void readNBT(Capability<ICap> cap, ICap inst, EnumFacing side, NBTBase nbt) {}
                }
                public static class PingMsg implements IMessage, IMessageHandler<PingMsg, IMessage> {
                    @Override public void fromBytes(ByteBuf buf) {}
                    @Override public void toBytes(ByteBuf buf) {}
                    @Override public IMessage onMessage(PingMsg msg, MessageContext ctx) { return null; }
                }
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    CapabilityManager.INSTANCE.register(ICap.class, new CapStorage(), CapImpl::new);
                    CapabilityManager.INSTANCE.register(ICap.class, new CapStorage(), CapImpl.class);
                    int nextId = 0;
                    NET.registerMessage(PingMsg.class, PingMsg.class, nextId, Side.CLIENT);
                    NET.registerMessage(PingMsg.class, PingMsg.class, nextId++, Side.SERVER);
                }
                @Mod.EventHandler
                public void init(FMLInitializationEvent event) {
                    System.out.println("init");
                }
                @Mod.EventHandler
                public void postInit(FMLPostInitializationEvent event) {
                    System.out.println("postInit");
                }
                @Mod.EventHandler
                public void loadComplete(FMLLoadCompleteEvent event) {
                    System.out.println("loadComplete");
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("LifecycleMod.java"))
        assertTrue("modEventBus.addListener(this::preInit);" in modOut, modOut)
        assertTrue("modEventBus.addListener(net.minecraftforge.eventbus.api.EventPriority.LOW, this::init);" in modOut, modOut)
        assertTrue("modEventBus.addListener(net.minecraftforge.eventbus.api.EventPriority.LOWEST, this::postInit);" in modOut, modOut)
        assertTrue("modEventBus.addListener(this::loadComplete);" in modOut, modOut)
        assertTrue("ModporterModBusRegistrations.registerCapability(ICap.class, new CapStorage(), CapImpl::new);" in modOut, modOut)
        assertEquals(2, Regex("""registerCapability\(""").findAll(modOut).count(), modOut)
        assertFalse("CapabilityManager.INSTANCE.register(" in modOut, modOut)
        assertTrue(modOut.contains("event.enqueueWork(modporterLifecycleTask);"), modOut)
        assertTrue(modOut.contains("Modporter lifecycle phase "), modOut)
        assertEquals(4, Regex("""enqueueWork\(modporterLifecycleTask\)""").findAll(modOut).count(), modOut)
        assertEquals(4, Regex("""modporterLifecycleTask\.run\(\);""").findAll(modOut).count(), modOut)
        assertTrue("DirectionProperty.create(\"facing\", net.minecraft.util.Direction.values())" in modOut, modOut)
        assertTrue("java.util.Optional.empty()" in modOut, modOut)
        assertEquals(1, Regex("""NET\.registerMessage\(""").findAll(modOut).count(), modOut)

        val regOut = Files.readString(pkgDir.resolve("ModporterModBusRegistrations.java"))
        assertTrue("QUEUED_CAPABILITIES" in regOut, regOut)
        assertTrue("public static <T> void registerCapability(" in regOut, regOut)
        assertTrue("private static void flushQueuedCapabilities()" in regOut, regOut)
        assertTrue("public static void onCommonSetup(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent event)" in regOut, regOut)
        assertEquals(2, Regex("""flushQueuedCapabilities\(\);""").findAll(regOut).count(), regOut)
    }

    @Test
    fun `resolves helper-wrapped registry names for tags and smelting and expands recipe constants`(@TempDir project: Path) {
        val pkgDir = project.resolve("src/main/java/com/example/datagenmod")
        val recipesDir = project.resolve("src/main/resources/assets/datagenmod/recipes")
        Files.createDirectories(pkgDir)
        Files.createDirectories(recipesDir)
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = "1.0.0"
            group = "com.example.datagenmod"
            archivesBaseName = "datagenmod"
            """.trimIndent(),
        )
        Files.writeString(
            recipesDir.resolve("_constants.json"),
            """
            [
              {
                "name": "STICKWOOD",
                "ingredient": { "type": "forge:ore_dict", "ore": "stickWood" }
              }
            ]
            """.trimIndent(),
        )
        Files.writeString(recipesDir.resolve("_factories.json"), "{}")
        Files.writeString(
            recipesDir.resolve("stick_recipe.json"),
            """
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["#"],
              "key": { "#": { "item": "#STICKWOOD" } },
              "result": { "item": "datagenmod:gshard" }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ModBlocks.java"),
            """
            package com.example.datagenmod;
            import net.minecraft.block.Block;
            public class ModBlocks {
                public static Block dark_log;
                public static Block crystal_ore;
                public static Block no_item_door;
                public static Block only_block;
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ModItems.java"),
            """
            package com.example.datagenmod;
            import net.minecraft.item.Item;
            public class ModItems {
                public static Item gem_shard;
                public static Item no_item_door;
                public static Item dynamic_thing;
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("DatagenMod.java"),
            """
            package com.example.datagenmod;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.init.Items;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemBlock;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            import net.minecraftforge.oredict.OreDictionary;

            @Mod(modid = DatagenMod.MOD_ID, name = "DatagenMod", version = "1.0.0")
            public class DatagenMod {
                public static final String MOD_ID = "datagenmod";
                private static final List<Block> BLOCKS = new ArrayList<>();
                private static final List<Item> ITEMS = new ArrayList<>();
                private static void registerBlock(Block block, String name) {
                    registerBlock(block, new ItemBlock(block), name);
                }
                private static void registerBlock(Block block, ItemBlock item, String name) {
                    BLOCKS.add(block.setRegistryName(new ResourceLocation(MOD_ID, name)));
                    registerItem(item, name);
                }
                private static void registerItem(Item item, String name) {
                    if (item != null) ITEMS.add(item.setRegistryName(new ResourceLocation(MOD_ID, name)));
                }
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    ModBlocks.dark_log = new Block(Material.WOOD);
                    ModBlocks.crystal_ore = new Block(Material.ROCK);
                    ModBlocks.no_item_door = new Block(Material.WOOD);
                    ModBlocks.only_block = new Block(Material.ROCK);
                    ModItems.gem_shard = new Item();
                    ModItems.no_item_door = new Item();
                    ModItems.dynamic_thing = new Item();
                    registerBlock(ModBlocks.dark_log, "dlog");
                    registerBlock(ModBlocks.crystal_ore, new ItemBlock(ModBlocks.crystal_ore), "core");
                    registerBlock(ModBlocks.no_item_door, null, "door_id");
                    registerBlock(ModBlocks.only_block, null, "only_block_id");
                    registerItem(ModItems.gem_shard, "gshard");
                    registerItem(ModItems.no_item_door, "door_id");
                    OreDictionary.registerOre("logWood", ModBlocks.dark_log);
                    OreDictionary.registerOre("oreDiamond", ModBlocks.crystal_ore);
                    OreDictionary.registerOre("gemShard", ModItems.gem_shard);
                    OreDictionary.registerOre("doorWood", ModBlocks.no_item_door);
                    OreDictionary.registerOre("doorWood", ModItems.no_item_door);
                    OreDictionary.registerOre("gemShard", ModBlocks.only_block);
                    OreDictionary.registerOre("gemShard", ModItems.dynamic_thing);
                    GameRegistry.addSmelting(ModBlocks.dark_log, new ItemStack(Items.COAL, 1, 1), 1.0F);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ResourcesAndDatapackPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val logsTag = Files.readString(project.resolve("src/main/resources/data/minecraft/tags/items/logs.json"))
        assertTrue("\"datagenmod:dlog\"" in logsTag, logsTag)
        assertFalse("dark_log" in logsTag, logsTag)

        val diamondTag = Files.readString(project.resolve("src/main/resources/data/forge/tags/items/ores/diamond.json"))
        assertTrue("\"datagenmod:core\"" in diamondTag, diamondTag)
        assertFalse("crystal_ore" in diamondTag, diamondTag)

        val shardTag = Files.readString(project.resolve("src/main/resources/data/forge/tags/items/gems/shard.json"))
        assertTrue("\"datagenmod:gshard\"" in shardTag, shardTag)
        assertTrue("\"id\": \"datagenmod:dynamic_thing\"" in shardTag, shardTag)
        assertTrue("\"required\": false" in shardTag, shardTag)
        assertFalse("only_block_id" in shardTag, shardTag)

        val doorTag = Files.readString(project.resolve("src/main/resources/data/forge/tags/items/door_wood.json"))
        assertTrue("\"datagenmod:door_id\"" in doorTag, doorTag)

        val recipesOutDir = project.resolve("src/main/resources/data/datagenmod/recipes")
        assertFalse(Files.exists(recipesOutDir.resolve("_constants.json")))
        assertFalse(Files.exists(recipesOutDir.resolve("_factories.json")))
        val stickRecipe = Files.readString(recipesOutDir.resolve("stick_recipe.json"))
        assertTrue("\"tag\": \"forge:rods/wooden\"" in stickRecipe, stickRecipe)
        assertFalse("#STICKWOOD" in stickRecipe, stickRecipe)
        val smeltingCoal = Files.readString(recipesOutDir.resolve("smelting_charcoal.json"))
        assertTrue("\"item\": \"datagenmod:dlog\"" in smeltingCoal, smeltingCoal)
        assertTrue("\"result\": \"minecraft:charcoal\"" in smeltingCoal, smeltingCoal)
    }

    @Test
    fun `tracks LoaderState and ModLoadingContext across lifecycle phases, filters unproven smelting, and flattens banner spawn_egg and fluid loot`(@TempDir project: Path) {
        val pkgDir = project.resolve("src/main/java/com/example/statemod")
        val recipesDir = project.resolve("src/main/resources/assets/statemod/recipes")
        val lootDir = project.resolve("src/main/resources/assets/statemod/loot_tables/chests")
        val bsDir = project.resolve("src/main/resources/assets/statemod/blockstates")
        Files.createDirectories(pkgDir)
        Files.createDirectories(recipesDir)
        Files.createDirectories(lootDir)
        Files.createDirectories(bsDir)
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = "1.0.0"
            group = "com.example.statemod"
            archivesBaseName = "statemod"
            """.trimIndent(),
        )
        Files.writeString(
            recipesDir.resolve("boss_egg.json"),
            """
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["#"],
              "key": { "#": { "item": "minecraft:obsidian" } },
              "result": {
                "type": "minecraft:item_nbt",
                "item": "minecraft:spawn_egg",
                "nbt": "{EntityTag:{id:\"statemod:boss\"}}"
              }
            }
            """.trimIndent(),
        )
        Files.writeString(
            lootDir.resolve("shrine.json"),
            """
            {
              "pools": [{
                "rolls": 1,
                "entries": [{ "type": "item", "name": "minecraft:banner", "weight": 1 }]
              }]
            }
            """.trimIndent(),
        )
        Files.writeString(
            bsDir.resolve("fluid.json"),
            """
            {
              "forge_marker": 1,
              "variants": {
                "water": { "model": "forge:fluid", "custom": { "fluid": "custom_water" } }
              }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("StateMod.java"),
            """
            package com.example.statemod;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraftforge.fml.common.Loader;
            import net.minecraftforge.fml.common.LoaderState;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLLoadCompleteEvent;
            import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.registry.GameRegistry;

            @Mod(modid = "statemod", name = "StateMod", version = "1.0.0")
            public class StateMod {
                public static boolean isPre() {
                    return Loader.instance().getLoaderState() == LoaderState.PREINITIALIZATION &&
                        Loader.instance().isInState(LoaderState.PREINITIALIZATION) &&
                        Loader.instance().hasReachedState(LoaderState.PREINITIALIZATION);
                }
                private static void addArmorRecycle(Item armorPiece, Item ingotOut) {
                    GameRegistry.addSmelting(armorPiece, new ItemStack(ingotOut), 1.0F);
                }
                @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) { System.out.println("pre"); }
                @Mod.EventHandler public void init(FMLInitializationEvent event) { System.out.println("init"); }
                @Mod.EventHandler public void postInit(FMLPostInitializationEvent event) { System.out.println("post"); }
                @Mod.EventHandler public void loadComplete(FMLLoadCompleteEvent event) { System.out.println("done"); }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ResourcesAndDatapackPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("StateMod.java"))
        assertTrue("\"modporter.1165.loaderState\", \"PREINITIALIZATION\"" in modOut, modOut)
        assertTrue("\"modporter.1165.loaderState\", \"INITIALIZATION\"" in modOut, modOut)
        assertTrue("\"modporter.1165.loaderState\", \"POSTINITIALIZATION\"" in modOut, modOut)
        assertTrue("\"modporter.1165.loaderState\", \"AVAILABLE\"" in modOut, modOut)
        assertTrue("setActiveContainer(modporterActiveContainer, modporterActiveExt)" in modOut, modOut)
        assertTrue("setActiveContainer(modporterPrevContainer, modporterPrevExt)" in modOut, modOut)
        assertTrue("System.clearProperty(\"modporter.1165.loaderState\");" in modOut, modOut)

        val loaderOut = Files.readString(pkgDir.resolve("ModporterLegacyLoader.java"))
        assertTrue("System.getProperty(\"modporter.1165.loaderState\")" in loaderOut, loaderOut)
        assertTrue("public boolean isInState(LoaderState state)" in loaderOut, loaderOut)
        assertTrue("public boolean hasReachedState(LoaderState state)" in loaderOut, loaderOut)
        val worldLookup = loaderOut.substringAfter("getDimensionWorld(int dimId) {").substringBefore("}")
        assertTrue("if (dimId == 0) return srv.func_241755_D_();" in worldLookup, worldLookup)
        assertTrue(worldLookup.trimEnd().endsWith("return null;"), worldLookup)
        assertFalse("hashCode()" in worldLookup)
        assertFalse("isDimensionRegistered(int dim) { return true;" in loaderOut)

        val recipesOutDir = project.resolve("src/main/resources/data/statemod/recipes")
        assertFalse(Files.exists(recipesOutDir.resolve("smelting_ingot_out.json")))
        assertFalse(Files.exists(recipesOutDir.resolve("smelting_ingotout.json")))
        val bossEgg = Files.readString(recipesOutDir.resolve("boss_egg.json"))
        assertTrue("\"item\": \"statemod:boss_spawn_egg\"" in bossEgg, bossEgg)

        val shrineLoot = Files.readString(project.resolve("src/main/resources/data/statemod/loot_tables/chests/shrine.json"))
        assertTrue("\"name\": \"minecraft:white_banner\"" in shrineLoot, shrineLoot)

        assertFalse(Files.exists(project.resolve("src/main/resources/data/statemod/loot_tables/blocks/fluid.json")))
    }

    @Test
    fun `defers IWorldGenerator execution off ChunkEvent Load and inspects flat worlds in getWorldType`(@TempDir project: Path) {
        val pkgDir = project.resolve("src/main/java/com/example/worldgenmod")
        Files.createDirectories(pkgDir)
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = "1.0.0"
            group = "com.example.worldgenmod"
            archivesBaseName = "worldgenmod"
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("WorldGenMod.java"),
            """
            package com.example.worldgenmod;
            import java.util.Random;
            import net.minecraft.world.World;
            import net.minecraft.world.WorldType;
            import net.minecraft.world.chunk.IChunkProvider;
            import net.minecraft.world.gen.IChunkGenerator;
            import net.minecraftforge.fml.common.IWorldGenerator;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.registry.GameRegistry;

            @Mod(modid = "worldgenmod", name = "WorldGenMod", version = "1.0.0")
            public class WorldGenMod {
                public static class Gen implements IWorldGenerator {
                    @Override
                    public void generate(Random random, int chunkX, int chunkZ, World world, IChunkGenerator cg, IChunkProvider cp) {
                        if (world.getWorldType() != WorldType.FLAT) {
                            world.getWorldInfo().getTerrainType();
                        }
                    }
                }
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    GameRegistry.registerWorldGenerator(new Gen(), 0);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("WorldGenMod.java"))
        assertTrue("ModporterLegacyWorldCompat.getWorldType(world)" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.getTerrainType(world.getWorldInfo())" in modOut, modOut)

        val compatOut = Files.readString(pkgDir.resolve("ModporterLegacyWorldCompat.java"))
        assertTrue("PENDING_CHUNKS_BY_WORLD" in compatOut, compatOut)
        assertTrue("TickEvent.WorldTickEvent" in compatOut, compatOut)
        assertTrue("WorldEvent.Unload" in compatOut, compatOut)
        assertTrue("areWorldGenNeighborsLoaded" in compatOut, compatOut)
        assertTrue("worldIn.isBlockPresent(bp)" in compatOut, compatOut)
        assertTrue("sw.isFlatWorld()" in compatOut, compatOut)
        assertTrue("dgs.hasFlatChunkGenerator()" in compatOut, compatOut)
    }

    @Test
    fun `deduplicates TERRAIN_GEN_BUS and ORE_GEN_BUS registrations merged into EVENT_BUS while preserving terrain-only listeners`(@TempDir project: Path) {
        val pkgDir = project.resolve("src/main/java/com/example/busdedup")
        Files.createDirectories(pkgDir)
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = "1.0.0"
            group = "com.example.busdedup"
            archivesBaseName = "busdedup"
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("CommonHooks.java"),
            """
            package com.example.busdedup;
            public class CommonHooks {}
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("SharedHooks.java"),
            """
            package com.example.busdedup;
            public class SharedHooks {
                public static final SharedHooks INSTANCE = new SharedHooks();
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("TerrainOnlyHooks.java"),
            """
            package com.example.busdedup;
            public class TerrainOnlyHooks {}
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("OtherInit.java"),
            """
            package com.example.busdedup;
            import net.minecraftforge.common.MinecraftForge;
            public class OtherInit {
                public static void registerMore() {
                    MinecraftForge.ORE_GEN_BUS.register(SharedHooks.INSTANCE);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("BusDedupMod.java"),
            """
            package com.example.busdedup;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

            @Mod(modid = "busdedup", name = "BusDedupMod", version = "1.0.0")
            public class BusDedupMod {
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    MinecraftForge.EVENT_BUS.register(new CommonHooks());
                    MinecraftForge.TERRAIN_GEN_BUS.register(new CommonHooks());
                    MinecraftForge.EVENT_BUS.register(SharedHooks.INSTANCE);
                    MinecraftForge.TERRAIN_GEN_BUS.register(new TerrainOnlyHooks());
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("BusDedupMod.java"))
        assertEquals(1, Regex("""EVENT_BUS\.register\(new CommonHooks\(\)\)""").findAll(modOut).count(), modOut)
        assertEquals(1, Regex("""EVENT_BUS\.register\(SharedHooks\.INSTANCE\)""").findAll(modOut).count(), modOut)
        assertEquals(1, Regex("""EVENT_BUS\.register\(new TerrainOnlyHooks\(\)\)""").findAll(modOut).count(), modOut)
        assertFalse("TERRAIN_GEN_BUS" in modOut, modOut)

        val otherOut = Files.readString(pkgDir.resolve("OtherInit.java"))
        assertFalse("SharedHooks.INSTANCE" in otherOut, otherOut)
        assertFalse("ORE_GEN_BUS" in otherOut, otherOut)
    }

    @Test
    fun `upgrades raw Multimap getAttributeModifiers overrides and vanilla attribute name literals`() {
        val project = temp.resolve("raw-multimap-attrs")
        val pkgDir = project.resolve("src/main/java/com/example/rawattr")
        Files.createDirectories(pkgDir)
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "rawattr", "name": "RawAttr", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("RawAttrMod.java"),
            """
            package com.example.rawattr;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "rawattr", name = "RawAttr", version = "1.0.0")
            public class RawAttrMod {}
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("CustomClub.java"),
            """
            package com.example.rawattr;
            import com.google.common.collect.Multimap;
            import net.minecraft.entity.SharedMonsterAttributes;
            import net.minecraft.entity.ai.attributes.AttributeModifier;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            public class CustomClub extends Item {
                @Override
                public Multimap getAttributeModifiers(EntityEquipmentSlot slot, ItemStack stack) {
                    Multimap map = super.getAttributeModifiers(slot, stack);
                    if (slot == EntityEquipmentSlot.MAINHAND) {
                        map.put(SharedMonsterAttributes.ATTACK_DAMAGE.getName(), new AttributeModifier(ATTACK_DAMAGE_MODIFIER, "Weapon modifier", 12.0D, 0));
                        map.put(SharedMonsterAttributes.ATTACK_SPEED.getName(), new AttributeModifier(ATTACK_SPEED_MODIFIER, "Weapon modifier", -2.4D, 0));
                        map.put("generic.armor", new AttributeModifier(ATTACK_SPEED_MODIFIER, "Armor modifier", 2.0D, 0));
                    }
                    return map;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val clubOut = Files.readString(pkgDir.resolve("CustomClub.java"))
        assertTrue("public com.google.common.collect.Multimap<net.minecraft.entity.ai.attributes.Attribute, net.minecraft.entity.ai.attributes.AttributeModifier> getAttributeModifiers" in clubOut, clubOut)
        assertTrue("com.google.common.collect.Multimap<net.minecraft.entity.ai.attributes.Attribute, net.minecraft.entity.ai.attributes.AttributeModifier> map =" in clubOut, clubOut)
        assertTrue("com.google.common.collect.HashMultimap.create(super.getAttributeModifiers(slot, stack))" in clubOut, clubOut)
        assertTrue("Attributes.ATTACK_DAMAGE," in clubOut, clubOut)
        assertTrue("Attributes.ATTACK_SPEED," in clubOut, clubOut)
        assertTrue("Attributes.ARMOR," in clubOut, clubOut)
        assertFalse(".getAttributeName()" in clubOut, clubOut)
        assertFalse(".getName()" in clubOut, clubOut)
    }

    @Test
    fun `rewrites IMC events, client world and render constructors, entity camera overrides, config comments, and dynamic AT entries`() {
        val project = temp.resolve("batch21-client-imc")
        val pkgDir = project.resolve("src/main/java/com/example/viewmod")
        Files.createDirectories(pkgDir)
        Files.createDirectories(project.resolve("src/main/resources"))
        Files.writeString(
            project.resolve("build.gradle"),
            """
            buildscript { repositories { mavenCentral() } dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' } }
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = '1.0.0'
            group = 'com.example.viewmod'
            archivesBaseName = 'viewmod'
            minecraft { version = '1.12.2-14.23.5.2860'; mappings = 'snapshot_20171003' }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "viewmod", "name": "ViewMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ViewMod.java"),
            """
            package com.example.viewmod;
            import com.google.common.collect.ImmutableList;
            import net.minecraft.command.ICommand;
            import net.minecraft.command.ServerCommandManager;
            import net.minecraft.server.MinecraftServer;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.common.config.Property;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLInterModComms.IMCEvent;
            import net.minecraftforge.fml.common.event.FMLInterModComms.IMCMessage;
            import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
            @Mod(modid = "viewmod", name = "ViewMod", version = "1.0.0")
            public class ViewMod {
                @Mod.EventHandler
                public void handleIMC(IMCEvent event) {
                    ImmutableList<IMCMessage> msgs = event.getMessages();
                }
                @Mod.EventHandler
                public void serverStart(FMLServerStartingEvent event) {
                    MinecraftServer srv = event.getServer();
                    ((ServerCommandManager) srv.getCommandManager()).registerCommand((ICommand) null);
                }
                public void configure(Configuration cfg) {
                    Property p = cfg.get("general", "flag", true);
                    p.setComment("test comment");
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ProxyClientWorld.java"),
            """
            package com.example.viewmod;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.entity.EntityPlayerSP;
            import net.minecraft.client.multiplayer.WorldClient;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.RenderGlobal;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.EnumDifficulty;
            import net.minecraft.world.GameType;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraft.world.WorldSettings;
            import net.minecraft.world.WorldType;
            import net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientCustomPacketEvent;
            import net.minecraftforge.fml.common.network.NetworkRegistry;
            public class ProxyClientWorld extends WorldClient {
                public ProxyClientWorld(int dim) {
                    super(Minecraft.getMinecraft().getConnection(), new WorldSettings(0L, GameType.SURVIVAL, true, false, WorldType.DEFAULT), dim, EnumDifficulty.NORMAL, Minecraft.getMinecraft().world.profiler);
                }
                public void renderStep(Minecraft mc, IBlockAccess access, BlockPos pos) {
                    RenderGlobal rg = new RenderGlobal(mc);
                    mc.renderGlobal = rg;
                    mc.displayWidth = 320;
                    mc.displayHeight = 240;
                    mc.gameSettings.thirdPersonView = 0;
                    mc.gameSettings.particleSetting = 1;
                    boolean ana = mc.gameSettings.anaglyph;
                    float fov = mc.gameSettings.fovSetting;
                    int lim = mc.gameSettings.limitFramerate;
                    boolean low = mc.isFramerateLimitBelowMax();
                    int tex = GlStateManager.generateTexture();
                    GlStateManager.glTexParameterf(3553, 10241, 9729.0f);
                    GlStateManager.glTexImage2D(3553, 0, 32856, 64, 64, 0, 6408, 5124, null);
                    GlStateManager.clear(16384);
                    mc.entityRenderer.renderWorld(0.5f, 0L);
                    boolean air = access.isAirBlock(pos);
                    this.tick();
                }
                public void onNet(ClientCustomPacketEvent evt) {
                    Object mgr = evt.getManager();
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("CameraDummy.java"),
            """
            package com.example.viewmod;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.entity.EntityPlayerSP;
            import net.minecraft.entity.Entity;
            import net.minecraft.item.ItemStack;
            import net.minecraft.world.World;
            public class CameraDummy extends EntityPlayerSP {
                public CameraDummy(World world) {
                    super(Minecraft.getMinecraft(), world, Minecraft.getMinecraft().getConnection(), null, null);
                }
                @Override public void clearActivePotions() {}
                @Override public void renderBrokenItemStack(ItemStack s) {}
                @Override public void dismountEntity(Entity e) {}
                @Override public boolean isInsideOfMaterial(Material m) { return false; }
                @Override public boolean isRiding() { return false; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ProxyServerChunkProvider.java"),
            """
            package com.example.viewmod;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.gen.ChunkProviderServer;
            public class ProxyServerChunkProvider extends ChunkProviderServer {
                @Override
                public Chunk loadChunk(int chunkX, int chunkZ) {
                    return super.loadChunk(chunkX, chunkZ);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val gradleOut = Files.readString(project.resolve("build.gradle"))
        assertTrue("if (file('src/main/resources/META-INF/accesstransformer.cfg').exists())" in gradleOut, gradleOut)

        val modOut = Files.readString(pkgDir.resolve("ViewMod.java"))
        assertTrue("InterModProcessEvent" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.FMLInterModComms.IMCEvent.fromEvent" in modOut, modOut)
        assertTrue("ModporterLegacyCommands.registerServerCommand" in modOut, modOut)

        val worldOut = Files.readString(pkgDir.resolve("ProxyClientWorld.java"))
        assertTrue("new net.minecraft.client.world.ClientWorld.ClientWorldInfo" in worldOut, worldOut)
        assertTrue("new WorldRenderer(mc, mc.getRenderTypeBuffers())" in worldOut, worldOut)
        assertTrue("mc.getMainWindow().width = (320)" in worldOut, worldOut)
        assertTrue("mc.getMainWindow().height = (240)" in worldOut, worldOut)
        assertTrue("mc.gameSettings.setPointOfView(" in worldOut, worldOut)
        assertTrue("ParticleStatus.byId(1)" in worldOut, worldOut)
        assertTrue("ModporterLegacyWorldCompat.LEGACY_ANAGLYPH" in worldOut, worldOut)
        assertTrue("mc.gameSettings.fov" in worldOut, worldOut)
        assertTrue("mc.gameSettings.framerateLimit" in worldOut, worldOut)
        assertTrue("TextureUtil.generateTextureId()" in worldOut, worldOut)
        assertTrue("org.lwjgl.opengl.GL11.glTexParameterf" in worldOut, worldOut)
        assertTrue("org.lwjgl.opengl.GL11.glTexImage2D(3553, 0, 32856, 64, 64, 0, 6408, 5124, (java.nio.ByteBuffer) null)" in worldOut, worldOut)
        assertTrue("RenderSystem.clear(16384, net.minecraft.client.Minecraft.IS_RUNNING_ON_MAC)" in worldOut, worldOut)
        assertTrue("new com.mojang.blaze3d.matrix.MatrixStack()" in worldOut, worldOut)
        assertTrue("access.getBlockState(pos).isAir(access, pos)" in worldOut, worldOut)
        assertTrue("this.tick(() -> true)" in worldOut, worldOut)

        val camOut = Files.readString(pkgDir.resolve("CameraDummy.java"))
        assertTrue("public boolean clearActivePotions()" in camOut, camOut)
        assertTrue("return false;" in camOut, camOut)
        assertTrue("public boolean isPassenger()" in camOut, camOut)
        assertFalse(Regex("""@Override\s+public\s+void\s+renderBrokenItemStack""").containsMatchIn(camOut), camOut)

        val atOut = Files.readString(project.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_71438_f # worldRenderer" in atOut, atOut)
        assertTrue("field_198129_p # width" in atOut, atOut)
        assertTrue("net.minecraft.world.biome.Biome" in atOut, atOut)

        val chunkOut = Files.readString(pkgDir.resolve("ProxyServerChunkProvider.java"))
        assertTrue("return super.getChunk(chunkX, chunkZ, true);" in chunkOut, chunkOut)
    }

    @Test
    fun `inspects applied gradle scripts, deduplicates dep versions, and binds catalog candidates by imported package prefix`(@TempDir temp: Path) {
        val project = temp.resolve("mod-project")
        val pkgDir = Files.createDirectories(project.resolve("src/main/java/com/example/consumer"))
        Files.writeString(
            project.resolve("build.gradle"),
            """
            group = 'com.example.consumer'
            archivesBaseName = 'consumer'
            apply from: 'dependencies.gradle'
            dependencies {
                deobfCompile "CraftTweaker2:CraftTweaker2-MC1120-Main:1.12-4.1.17.536"
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("dependencies.gradle"),
            """
            repositories {
                maven { url "http://maven.blamejared.com/" }
                maven { url "http://maven.example.org/repo/" }
            }
            dependencies {
                // compile "com.example.lib:libmod:1.0:dev"
                deobfCompile "CraftTweaker2:CraftTweaker2-MC1120-Main:1.12-4.1.2.404"
                deobfCompile "mezz.jei:jei_1.12.2:4.15.0.268:api"
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("ConsumerMod.java"),
            """
            package com.example.consumer;
            import com.example.libmod.api.IViewApi;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "consumer", version = "1.0.0")
            public class ConsumerMod {
                private IViewApi viewApi;
            }
            """.trimIndent(),
        )

        val consumerMeta = Forge1122ProjectMetadata.inspect(project)
        assertEquals(
            listOf("CraftTweaker2:CraftTweaker2-MC1120-Main:1.12-4.1.17.536", "mezz.jei:jei_1.12.2:4.15.0.268:api"),
            consumerMeta.externalDependencies.map { it.notation },
        )
        assertTrue("https://maven.blamejared.com" in consumerMeta.externalMavenUrls)
        assertTrue("https://maven.example.org/repo" in consumerMeta.externalMavenUrls)

        val catalogRoot = temp.resolve("catalog")
        val jarPath = catalogRoot.resolve("repo/com/example/libmod/libmod/1.0.0/libmod-1.0.0.jar")
        Files.createDirectories(jarPath.parent)
        val jarBytes = "dummy-jar".toByteArray()
        Files.write(jarPath, jarBytes)
        val receiptPath = temp.resolve("runs/libmod/verify-receipt.json")
        Files.createDirectories(receiptPath.parent)
        val receiptBytes = """{"verified":true}""".toByteArray()
        Files.write(receiptPath, receiptBytes)
        fun sha(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        val manifest = catalogRoot.resolve("port-catalog.json")
        Files.writeString(
            manifest,
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "com.example.libmod:libmod",
                  "targetPlatform": "forge@1.16.5",
                  "coordinate": "com.example.libmod:libmod:1.0.0",
                  "repository": "repo",
                  "sha256": "${sha(jarBytes)}",
                  "upstreamUrl": "https://example.invalid/libmod",
                  "sourceRevision": "0123456789abcdef0123456789abcdef01234567",
                  "license": "MIT",
                  "packagePrefixes": ["com.example.libmod."],
                  "validationReceipt": "../runs/libmod/verify-receipt.json",
                  "validationReceiptSha256": "${sha(receiptBytes)}"
                }
              ]
            }
            """.trimIndent(),
        )
        val verified = com.modporter.dependencies.PortCandidateCatalog.load(manifest)
            .verifyFor(com.modporter.platforms.PlatformCoordinate("forge", "1.16.5"))
        val matched = Forge1122To1165GradleBuildPass.selectMatchingPortCandidates(
            verified,
            consumerMeta,
            Files.readString(project.resolve("build.gradle")),
        )
        assertEquals(listOf("com.example.libmod:libmod:1.0.0"), matched.map { it.entry.coordinate })

        // Self-defining project must not bind itself even if its modid differs
        val selfProject = temp.resolve("self-project")
        val selfPkgDir = Files.createDirectories(selfProject.resolve("src/main/java/com/example/libmod/api"))
        Files.writeString(selfPkgDir.resolve("IViewApi.java"), "package com.example.libmod.api;\nimport com.example.libmod.api.IViewApi;\npublic interface IViewApi {}\n")
        Files.writeString(selfProject.resolve("build.gradle"), "archivesBaseName = 'renamed'\n")
        val selfMeta = Forge1122ProjectMetadata.inspect(selfProject)
        assertTrue(
            Forge1122To1165GradleBuildPass.selectMatchingPortCandidates(
                verified,
                selfMeta,
                Files.readString(selfProject.resolve("build.gradle")),
            ).isEmpty(),
        )
    }

    @Test
    fun `rewrites Batch 24 TESR fields, TexGen, models, biome and fluid getters, worlds, directions, and applied new-File gradle deps`(@TempDir temp: Path) {
        val project = temp.resolve("b24")
        val pkgDir = Files.createDirectories(project.resolve("src/main/java/com/example/b24"))
        Files.writeString(
            project.resolve("build.properties"),
            "lib_ver=1.2.3\n",
        )
        Files.writeString(
            project.resolve("build.gradle"),
            """
            group = 'com.example.b24'
            archivesBaseName = 'b24'
            ext.configFile = file "build.properties"
            apply from: new File(rootProject.projectDir, 'dependencies.gradle')
            dependencies {
                provided "com.example:api:${'$'}{config.lib_ver}"
            }
            """.trimIndent(),
        )
        Files.writeString(
            project.resolve("dependencies.gradle"),
            """
            repositories { maven { url "http://repo.example.org/maven" } }
            dependencies { deobfCompile "com.example:extra:2.0.0" }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("B24Mod.java"),
            """
            package com.example.b24;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.entity.EntityPlayerSP;
            import net.minecraft.client.gui.Gui;
            import net.minecraft.client.model.PositionTextureVertex;
            import net.minecraft.client.model.TexturedQuad;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.world.WorldProvider;
            import net.minecraft.world.biome.Biome;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.capability.FluidTankProperties;
            import net.minecraftforge.fml.common.Mod;

            @Mod(modid = "b24", version = "1.0.0")
            public class B24Mod extends WorldProvider {
                @Override
                protected void init() {}

                public void sample(Minecraft mc, MinecraftServer server, Biome biome, Fluid fluid, EnumFacing dir, Block blk, EntityPlayerSP player, Configuration cfg, Gui gui) {
                    boolean fancy = mc.gameSettings.fancyGraphics;
                    GlStateManager.texGen(GlStateManager.TexGen.S, 9217);
                    GlStateManager.enableTexGenCoord(GlStateManager.TexGen.S);
                    GlStateManager.disableTexGenCoord(GlStateManager.TexGen.S);
                    int n = server.worlds.length;
                    EnumFacing r = dir.rotateAround(EnumFacing.Axis.Y);
                    boolean snow = biome.getEnableSnow();
                    int wc = biome.getWaterColorMultiplier();
                    float temp = biome.getDefaultTemperature();
                    int fc = fluid.getColor();
                    int fd = fluid.getDensity();
                    String pname = player.getDisplayNameString();
                    blk.setHarvestLevel("pickaxe", 1, blk.getDefaultState());
                    cfg.get("cat", "k", 1.0F).set(2.5f);
                    gui.drawModalRectWithCustomSizedTexture(1, 2, 3, 4, 5, 6, 7, 8);
                    new FluidTankProperties((FluidStack) null, 1000);
                    new ModelBox(null, 0, 0, 0f, 0f, 0f, 1, 1, 1, 0f);
                }

                public static class ModelBox {
                    private PositionTextureVertex[] verts = new PositionTextureVertex[4];
                    private TexturedQuad quad = new TexturedQuad(verts);
                    public ModelBox(Object mr, int tx, int ty, float x, float y, float z, int w, int h, int d, float s) {}
                }

                public static class CustomTesr extends TileEntitySpecialRenderer<TileEntity> {
                    @Override
                    public void render(TileEntity te, double x, double y, double z, float partialTicks, int destroyStage, float alpha) {
                        x += 0.5;
                        z += 0.5;
                        this.bindTexture(new ResourceLocation("b24", "tex.png"));
                        this.getFontRenderer();
                        double dx = te.getDistanceSq(rendererDispatcher.entityX, rendererDispatcher.entityY, rendererDispatcher.entityZ);
                        float yaw = rendererDispatcher.entityYaw;
                    }
                }
            }
            """.trimIndent(),
        )

        val meta = Forge1122ProjectMetadata.inspect(project)
        assertEquals(listOf("com.example:api:1.2.3", "com.example:extra:2.0.0"), meta.externalDependencies.map { it.notation })
        assertTrue("https://repo.example.org/maven" in meta.externalMavenUrls)

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("B24Mod.java"))
        assertFalse("final double x = 0.0D;" in modOut, modOut)
        assertTrue("double x = 0.0D;" in modOut, modOut)
        assertTrue("this.renderDispatcher.textureManager.bindTexture(" in modOut, modOut)
        assertTrue("this.renderDispatcher.getFontRenderer()" in modOut, modOut)
        assertTrue("renderDispatcher).renderInfo.getProjectedView().x" in modOut, modOut)
        assertTrue("renderDispatcher).renderInfo.getYaw()" in modOut, modOut)
        assertTrue("graphicFanciness != net.minecraft.client.settings.GraphicsFanciness.FAST" in modOut, modOut)
        assertTrue("com.mojang.blaze3d.platform.GlStateManager.texGenMode(com.mojang.blaze3d.platform.GlStateManager.TexGen.S, 9217)" in modOut, modOut)
        assertTrue("com.mojang.blaze3d.platform.GlStateManager.enableTexGen(com.mojang.blaze3d.platform.GlStateManager.TexGen.S)" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.getServerWorlds(server).length" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.rotateAround(dir" in modOut, modOut)
        assertTrue("(biome).getPrecipitation() == net.minecraft.world.biome.Biome.RainType.SNOW" in modOut, modOut)
        assertTrue("(biome).getWaterColor()" in modOut, modOut)
        assertTrue("(biome).getTemperature()" in modOut, modOut)
        assertTrue("fluid.getAttributes().getColor()" in modOut, modOut)
        assertTrue("fluid.getAttributes().getDensity()" in modOut, modOut)
        assertTrue("player.getDisplayName().getString()" in modOut, modOut)
        assertFalse("setHarvestLevel" in modOut, modOut)
        assertTrue("net.minecraft.client.gui.AbstractGui.blit(new com.mojang.blaze3d.matrix.MatrixStack()" in modOut, modOut)
        assertFalse("ModporterLegacyModels.newModelBox" in modOut, modOut)
        assertTrue("new ModelBox(" in modOut, modOut)

        val modelsOut = Files.readString(pkgDir.resolve("ModporterLegacyModels.java"))
        assertTrue("public static class PositionTextureVertex" in modelsOut, modelsOut)
        assertTrue("public static class TexturedQuad" in modelsOut, modelsOut)

        val fluidsOut = Files.readString(pkgDir.resolve("ModporterLegacyFluids.java"))
        assertTrue("public FluidTankProperties(@Nullable FluidStack contents, int capacity)" in fluidsOut, fluidsOut)
        assertTrue("public int getMaxRenderHeightMeta()" in fluidsOut, fluidsOut)

        val cfgOut = Files.readString(pkgDir.resolve("ModporterLegacyConfiguration.java"))
        assertTrue("public void set(double v)" in cfgOut, cfgOut)
    }

    @Test
    fun `rewrites super setCreativeTab and rotateBlock safely and normalizes scheme-less maven URLs`(@TempDir temp: Path) {
        val project = temp.resolve("b25")
        val pkgDir = Files.createDirectories(project.resolve("src/main/java/com/example/b25"))
        Files.writeString(
            project.resolve("build.gradle"),
            """
            group = 'com.example.b25'
            archivesBaseName = 'b25'
            repositories {
                maven { url = 'modmaven.k-4u.nl' }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("B25Mod.java"),
            """
            package com.example.b25;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.creativetab.CreativeTabs;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraftforge.fml.common.Mod;

            @Mod(modid = "b25", version = "1.0.0")
            public class B25Mod {
                public static class BaseBlock extends Block {
                    public BaseBlock() { super(Material.ROCK); }
                    public BaseBlock withTab() {
                        super.setCreativeTab(CreativeTabs.BUILDING_BLOCKS);
                        return this;
                    }
                    public BaseBlock withSound(net.minecraft.block.SoundType sound) {
                        super.setSoundType(sound);
                        return this;
                    }
                    public Block returnSound(net.minecraft.block.SoundType sound) {
                        return super.setSoundType(sound);
                    }
                    @Override
                    public boolean rotateBlock(World world, BlockPos pos, EnumFacing axis) {
                        return super.rotateBlock(world, pos, axis);
                    }
                }
                public static class SubBlock extends BaseBlock {
                    @Override
                    public boolean rotateBlock(World world, BlockPos pos, EnumFacing axis) {
                        return super.rotateBlock(world, pos, axis);
                    }
                }
            }
            """.trimIndent(),
        )

        val meta = Forge1122ProjectMetadata.inspect(project)
        assertTrue("https://modmaven.k-4u.nl" in meta.externalMavenUrls)

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("B25Mod.java"))
        assertTrue("ModporterModBusRegistrations.setBlockCreativeTab(this," in modOut, modOut)
        assertTrue("ModporterLegacyBlockState.rotateBlock(this, world, pos, axis)" in modOut, modOut)
        assertTrue("return super.rotateBlock(world, pos, axis);" in modOut, modOut)
        assertFalse(modOut.contains("\n        this;") || modOut.contains("\n            this;"), modOut)
        assertFalse("setSoundType" in modOut, modOut)
        assertTrue("return this;" in modOut, modOut)
    }

    @Test
    fun `batch 27 generic bridges, mappings, tooltip list, raytrace, and super rewrites`(
        @TempDir temp: Path,
    ) {
        val project = temp.resolve("b27")
        val pkgDir = Files.createDirectories(project.resolve("src/main/java/com/example/b27"))
        Files.writeString(
            project.resolve("build.gradle"),
            """
            group = 'com.example.b27'
            archivesBaseName = 'b27'
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("B27Mod.java"),
            """
            package com.example.b27;
            import java.util.List;
            import java.util.Random;
            import net.minecraft.advancements.critereon.ItemPredicate;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockBush;
            import net.minecraft.block.IGrowable;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.properties.PropertyBool;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.util.ITooltipFlag;
            import net.minecraft.command.ICommandSender;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemRecord;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTException;
            import net.minecraft.util.IStringSerializable;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.RayTraceResult;
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.util.text.Style;
            import net.minecraft.util.text.TextComponentString;
            import net.minecraft.world.Explosion;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.BiomeColorHelper;
            import net.minecraft.world.ColorizerGrass;
            import net.minecraft.world.ColorizerFoliage;
            import net.minecraft.world.storage.loot.conditions.LootCondition;
            import net.minecraftforge.common.ForgeChunkManager;
            import net.minecraftforge.common.ForgeHooks;
            import net.minecraftforge.common.IRarity;
            import net.minecraftforge.common.property.Properties;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fml.common.FMLLog;
            import net.minecraftforge.fml.common.Optional;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.registry.ForgeRegistries;
            import net.minecraftforge.oredict.OreDictionary;
            import net.minecraftforge.oredict.ShapedOreRecipe;
            import net.minecraftforge.registries.ForgeRegistry;

            @Mod(modid = "b27", version = "1.0.0")
            public class B27Mod {
                public static final net.minecraftforge.common.property.IUnlistedProperty<Boolean> UPROP = Properties.toUnlisted(PropertyBool.create("u"));
                public interface IBaseTag extends IStringSerializable {}
                public static abstract class BaseTag implements IBaseTag {
                    @Override public String getName() { return "base"; }
                }
                public static void send(ICommandSender sender) {}
                public static void addTip(List<String> lines, String msg) { lines.add(msg); }

                public static class MyBush extends BlockBush implements IGrowable {
                    public MyBush() { super(); }
                    @Override public boolean canGrow(World worldIn, BlockPos pos, IBlockState state, boolean isClient) { return false; }
                    @Override public boolean canUseBonemeal(World worldIn, Random rand, BlockPos pos, IBlockState state) { return false; }
                    @Override public void grow(World worldIn, Random rand, BlockPos pos, IBlockState state) {
                        ForgeHooks.onCropsGrowPost(worldIn, pos, state, worldIn.getBlockState(pos));
                    }
                    public boolean checkStay(World w, BlockPos p, IBlockState st) { return super.canBlockStay(w, p, st); }
                    public Block.EnumOffsetType getOffsetType() { return Block.EnumOffsetType.XYZ; }
                    @Override public void addInformation(ItemStack stack, World worldIn, List<String> tooltip, ITooltipFlag flagIn) {
                        B27Mod.addTip(tooltip, "hi");
                    }
                }

                public static class MyDisc extends ItemRecord {
                    public MyDisc(String name, SoundEvent sound) { super(name, sound); }
                    @Override public String getRecordNameLocal() { return "disc"; }
                    public IRarity getRarityLevel(ItemStack st) { return IRarity.RARE; }
                }

                public void testAll(World world, BlockPos pos, EntityPlayer player, Entity ent, Fluid fluid, Block b) throws NBTException {
                    send(player);
                    Style st = new Style();
                    BlockPos.MutableBlockPos mut = new BlockPos.MutableBlockPos(pos);
                    Explosion exp = new Explosion(world, ent, 0, 0, 0, 1.0F, true, true);
                    ITextComponent tc = new TextComponentString("a").appendSibling(new TextComponentString("b"));
                    RayTraceResult picked = new net.minecraft.util.math.RayTraceResult(ent);
                    picked.hitVec = new Vec3d(1, 2, 3);
                    Object cont = player.inventoryContainer;
                    int visc = fluid.getViscosity();
                    boolean oreOk = OreDictionary.doesOreNameExist("ingotIron");
                    ((ForgeRegistry) ForgeRegistries.RECIPES).remove(null);
                    ShapedOreRecipe rec = new ShapedOreRecipe(null, b, false, "a", 'a', b);
                    int grass = BiomeColorHelper.getGrassColorAtPos(world, pos) + ColorizerGrass.getGrassColor(0.5D, 1.0D) + ColorizerFoliage.getFoliageColor(0.5D, 1.0D);
                    FMLLog.bigWarning("warn %s", grass);
                    ForgeChunkManager.Ticket tk = ForgeChunkManager.requestTicket(this, world, ForgeChunkManager.Type.NORMAL);
                    ItemPredicate[] ip = null;
                    LootCondition lc = null;
                    helperCall();
                }

                @Optional.Method(modid = "missingmod")
                private void helperCall() {}
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("B27Mod.java"))
        assertTrue("net.minecraft.advancements.criterion.ItemPredicate" in modOut, modOut)
        assertTrue("net.minecraft.loot.conditions.ILootCondition" in modOut, modOut)
        assertTrue("net.minecraft.item.Rarity" in modOut, modOut)
        assertTrue("com.mojang.brigadier.exceptions.CommandSyntaxException" in modOut, modOut)
        assertTrue("extends MusicDiscItem" in modOut, modOut)
        assertTrue("super(1, sound," in modOut, modOut)
        assertTrue("net.minecraft.block.AbstractBlock.OffsetType" in modOut, modOut)
        assertTrue("BiomeColors.getGrassColor(" in modOut, modOut)
        assertTrue("GrassColors.get(" in modOut, modOut)
        assertTrue("FoliageColors.get(" in modOut, modOut)
        assertTrue("ModporterLegacyCommands.asSender(player)" in modOut, modOut)
        assertTrue("net.minecraft.util.text.Style.EMPTY" in modOut, modOut)
        assertTrue("new net.minecraft.util.math.BlockPos.Mutable().setPos(pos)" in modOut, modOut)
        assertTrue("net.minecraft.world.Explosion.Mode.DESTROY" in modOut, modOut)
        assertTrue("(net.minecraft.util.DamageSource) null, (net.minecraft.world.ExplosionContext) null" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.appendSibling(" in modOut, modOut)
        assertTrue("ForgeHooks.onCropsGrowPost(worldIn, pos, state)" in modOut, modOut)
        assertTrue("public void grow(net.minecraft.world.server.ServerWorld worldIn" in modOut, modOut)
        assertTrue("super.isValidPosition(st, w, p)" in modOut, modOut)
        assertTrue("player.container" in modOut, modOut)
        assertTrue("fluid.getAttributes().getViscosity()" in modOut, modOut)
        assertTrue("public String getString()" in modOut, modOut)
        assertTrue("private void helperCall()" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.asStringTooltipList(tooltip)" in modOut, modOut)
        assertTrue("ForgeChunkManager.Ticket" in modOut && "ModporterLegacyWorldCompat.FMLLog" !in modOut || "FMLLog.bigWarning" in modOut, modOut)
        assertFalse("ForgeRegistry" in modOut && "ForgeRegistries.RECIPES" in modOut, modOut)
        assertTrue("new net.minecraft.util.math.EntityRayTraceResult(ent, new Vector3d(1, 2, 3))" in modOut || "picked.hitVec" !in modOut, modOut)

        val compatOut = Files.readString(pkgDir.resolve("ModporterLegacyWorldCompat.java"))
        assertTrue("public static final class ForgeChunkManager" in compatOut, compatOut)
        assertTrue("public static final class FMLLog" in compatOut, compatOut)
        assertTrue("public static boolean doesOreNameExist" in compatOut, compatOut)
        assertTrue("public ShapedOreRecipe(ResourceLocation group, net.minecraft.block.Block result" in compatOut, compatOut)
        assertTrue("public java.util.Set<java.util.Map.Entry<ResourceLocation, ICraftingRecipe>> getEntries()" in compatOut, compatOut)
        assertTrue("public static java.util.List<String> asStringTooltipList" in compatOut, compatOut)

        val stateOut = Files.readString(pkgDir.resolve("ModporterLegacyBlockState.java"))
        assertTrue("public static <V extends Comparable<V>> IUnlistedProperty<V> toUnlisted" in stateOut, stateOut)
    }

    @Test
    fun `rewrites shadowed parameter scopes, tooltip event helpers, enqueueWork returns, FontRenderer shadow, UniversalBucket, MovingSound, TileEntity unload, and Particle AT`(@TempDir tempDir: Path) {
        val project = tempDir.resolve("b28mod")
        val pkgDir = project.resolve("src/main/java/com/example/b28")
        Files.createDirectories(pkgDir)
        Files.writeString(
            project.resolve("build.gradle"),
            "dependencies { }",
        )
        Files.writeString(
            pkgDir.resolve("B28Mod.java"),
            """
            package com.example.b28;

            import java.util.List;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.audio.MovingSound;
            import net.minecraft.client.gui.FontRenderer;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.item.ItemStack;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.SoundCategory;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.translation.I18n;
            import net.minecraft.world.Explosion;
            import net.minecraft.world.World;
            import net.minecraftforge.event.entity.player.ItemTooltipEvent;
            import net.minecraftforge.event.world.ChunkDataEvent;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.UniversalBucket;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

            @Mod(modid = "b28", version = "1.0.0")
            public class B28Mod {
                public static void cleanupTooltip(List<String> lines, boolean flag) {}

                public void updatePlayer(final EntityPlayerMP EntityPlayerMP) {
                    EntityPlayerMP.getUniqueID();
                }

                public void onTip(ItemTooltipEvent event, boolean flag) {
                    cleanupTooltip(event.getToolTip(), flag);
                }

                public void onChunkData(ChunkDataEvent.Load event) {
                    if (!event.getWorld().isRemote) {
                        World w = event.getWorld();
                    }
                }

                public void drawText(FontRenderer font, boolean hasShadow, Particle p, FluidStack fs, Block b, World w, BlockPos pos) {
                    font.drawString("hi", 1, 2, 0xFFFFFF, hasShadow);
                    font.drawString("no", 1, 2, 0xFFFFFF, false);
                    p.setAlphaF(0.5F);
                    boolean ok = I18n.canTranslate("k");
                    String fname = fs.getLocalizedName();
                    float res = b.getExplosionResistance(null);
                    boolean loaded = w.isBlockLoaded(pos, false);
                }

                public static class MyMsg implements IMessage, IMessageHandler<MyMsg, IMessage> {
                    @Override public void fromBytes(io.netty.buffer.ByteBuf buf) {}
                    @Override public void toBytes(io.netty.buffer.ByteBuf buf) {}
                    @Override public IMessage onMessage(MyMsg msg, MessageContext ctx) {
                        if (msg == null) {
                            return null;
                        }
                        // trailing return
                        return null;
                    }
                }

                public static class MySound extends MovingSound {
                    float x, y, z;
                    public MySound(SoundEvent evt) { super(evt, SoundCategory.AMBIENT); this.xPosF = 1.0F; }
                    @Override public void update() { this.xPosF = 2.0F; }
                }

                public static class MyBucket extends UniversalBucket {
                    public MyBucket() { super(1000, ItemStack.EMPTY, true); }
                }

                public static class MyTile extends TileEntity {
                    @Override public void onChunkUnload() { super.onChunkUnload(); }
                }

                public static class MyBlock extends Block {
                    public MyBlock() { super(Material.ROCK); }
                    @Override public void onBlockClicked(World world, BlockPos pos, EntityPlayer player) {
                        super.onBlockClicked(world, pos, player);
                    }
                    @Override public void onBlockExploded(World world, BlockPos pos, Explosion exp) {
                        super.onBlockExploded(world, pos, exp);
                    }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("B28Mod.java"))
        assertTrue("EntityPlayerMP.getUniqueID();" in modOut, modOut)
        assertTrue("ServerPlayerEntity.getUniqueID" !in modOut, modOut)
        assertTrue("cleanupTooltip(" in modOut && "ModporterLegacyWorldCompat.asStringTooltipList(event.getToolTip()), flag)" in modOut, modOut)
        assertTrue("!event.getWorld().isRemote()" in modOut, modOut)
        assertTrue("World w = ((net.minecraft.world.World) (event.getWorld()));" in modOut, modOut)
        assertTrue("if (hasShadow)" in modOut && "drawStringWithShadow(" in modOut, modOut)
        assertTrue("LanguageMap.getInstance().func_230506_b_(\"k\")" in modOut, modOut)
        assertTrue("(fs).getDisplayName().getString()" in modOut, modOut)
        assertTrue("b.getExplosionResistance()" in modOut, modOut)
        assertTrue("w.isBlockLoaded(pos)" in modOut, modOut)
        assertTrue("return null;" !in modOut, modOut)
        assertTrue("public void tick()" in modOut && "super.x =" in modOut, modOut)
        assertTrue("extends ModporterLegacyFluids.UniversalBucket" in modOut, modOut)
        assertTrue("public void onChunkUnloaded()" in modOut && "super.onChunkUnloaded();" in modOut, modOut)
        assertTrue("public void onBlockClicked(net.minecraft.block.BlockState modporterState" in modOut, modOut)
        assertTrue("super.onBlockClicked(modporterState, world, pos, player)" in modOut, modOut)
        assertTrue("public void onBlockExploded(net.minecraft.block.BlockState modporterState" in modOut, modOut)

        val fluidsOut = Files.readString(pkgDir.resolve("ModporterLegacyFluids.java"))
        assertTrue("public static class UniversalBucket extends net.minecraft.item.Item" in fluidsOut, fluidsOut)

        val atOut = Files.readString(project.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("public net.minecraft.client.particle.Particle func_82338_g(F)V # setAlphaF" in atOut, atOut)
    }

    @Test
    fun `rewrites local api jars, world provider guards, teleporters, delegate chunks, inactive optionals, silver switch, packets, and recipe registry helpers`(@TempDir tempDir: Path) {
        val project = tempDir.resolve("b29mod")
        val pkgDir = project.resolve("src/main/java/com/example/b29")
        val libsDir = project.resolve("libs")
        Files.createDirectories(pkgDir)
        Files.createDirectories(libsDir)
        Files.write(libsDir.resolve("custom-api-1.0.jar"), byteArrayOf(0x50, 0x4B, 0x05, 0x06) + ByteArray(18))
        Files.writeString(project.resolve("build.gradle"), "dependencies { }")

        Files.writeString(
            pkgDir.resolve("B29CustomText.java"),
            """
            package com.example.b29;
            import net.minecraft.util.text.TextComponentString;
            public class B29CustomText extends TextComponentString {
                public B29CustomText(String msg) { super(msg); }
                @Override public TextComponentString createCopy() { return new B29CustomText(getText()); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("B29Teleporter.java"),
            """
            package com.example.b29;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            import net.minecraftforge.common.util.ITeleporter;
            public class B29Teleporter implements ITeleporter {
                @Override public void placeEntity(World world, Entity entity, float yaw) {
                    if (world != null) entity.setLocationAndAngles(0, 64, 0, yaw, 0);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("B29Chunk.java"),
            """
            package com.example.b29;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.Chunk;
            public class B29Chunk extends Chunk {
                public B29Chunk(World w, int cx, int cz) { super(w, cx, cz); }
                @Override public boolean isAtLocation(int x, int z) { return x == this.x && z == this.z; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("B29Mod.java"),
            """
            package com.example.b29;

            import net.minecraft.block.Block;
            import net.minecraft.block.BlockLog;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.audio.MovingSound;
            import net.minecraft.client.particle.ParticleFirework;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityTrackerEntry;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.init.Blocks;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.item.EnumDyeColor;
            import net.minecraft.item.ItemArmor;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.crafting.IRecipe;
            import net.minecraft.network.play.server.SPacketEntityEquipment;
            import net.minecraft.network.play.server.SPacketEntityVelocity;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.SoundCategory;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.Biome;
            import net.minecraftforge.common.ForgeChunkManager;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.fluids.FluidRegistry;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.Optional;
            import net.minecraftforge.fml.common.registry.VillagerRegistry;
            import net.minecraftforge.oredict.OreDictionary;

            @Mod(modid = "b29", version = "1.0.0")
            @Optional.InterfaceList({
                @Optional.Interface(iface = "com.thirdparty.api.IService", modid = "thirdparty")
            })
            public class B29Mod {
                public static class Pojo {
                    public String provider = "x";
                    public String getDisplayName() { return "pojo"; }
                }

                @Optional.Method(modid = "thirdparty")
                @Override
                public boolean onServicePing(com.thirdparty.api.IService svc) {
                    svc.ping(this);
                    return true;
                }

                public void exercise(
                    Pojo pojo, World world, BlockPos pos, IBlockState state, ItemStack stack,
                    Capability<Object> cap, EntityPlayerMP player, Entity entity, ItemArmor armor, IRecipe recipe
                ) {
                    onServicePing(null);
                    String p = pojo.provider;
                    String dn = pojo.getDisplayName();
                    Biome.BiomeProperties props = new Biome.BiomeProperties("void").setRainDisabled();
                    boolean airDiff = state != Blocks.AIR.getDefaultState();
                    String[] ores = OreDictionary.getOreNames();
                    int dyeColor;
                    switch (EnumDyeColor.SILVER) {
                        case SILVER: dyeColor = 1; break;
                        default: dyeColor = 0; break;
                    }
                    Object c = cap.cast(this);
                    int armorPts = armor.damageReduceAmount;
                    Configuration fcCfg = ForgeChunkManager.getConfig();
                    FluidRegistry.lookupFluidForBlock(state.getBlock());
                    recipe.setRegistryName(new ResourceLocation("b29", "test"));
                    ResourceLocation rName = recipe.getRegistryName();
                    player.connection.sendPacket(new SPacketEntityVelocity(entity.getEntityId(), 0.0, 0.1, 0.0));
                    player.connection.sendPacket(new SPacketEntityEquipment(entity.getEntityId(), EntityEquipmentSlot.MAINHAND, stack));
                    EntityTrackerEntry entry = new EntityTrackerEntry(entity, 0, 0, 0, false);
                    ParticleFirework.Spark spark = null;
                    for (BlockPos.MutableBlockPos m : BlockPos.getAllInBoxMutable(pos, pos)) {
                        if (state.getValue(BlockLog.VARIANT) != null) break;
                    }
                    VillagerRegistry.VillagerProfession prof = new VillagerRegistry.VillagerProfession("b29:tech", "t", "z");
                }

                public static class LoopSound extends MovingSound {
                    public LoopSound(SoundEvent evt) { super(evt, SoundCategory.AMBIENT); }
                    @Override public void update() { this.donePlaying = true; }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val gradleOut = Files.readString(project.resolve("build.gradle"))
        assertTrue("modporterExternalApi files('libs/custom-api-1.0.jar')" in gradleOut, gradleOut)
        assertTrue("remapLegacyApiJars" in gradleOut, gradleOut)

        val modOut = Files.readString(pkgDir.resolve("B29Mod.java"))
        assertTrue("String p = pojo.provider;" in modOut, modOut)
        assertTrue("worldProvider(pojo)" !in modOut, modOut)
        assertTrue("String dn = pojo.getDisplayName();" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.BiomeProperties props = new ModporterLegacyWorldCompat.BiomeProperties" in modOut, modOut)
        assertTrue("return false;" in modOut && "svc.ping" !in modOut, modOut)
        assertTrue("case LIGHT_GRAY:" in modOut, modOut)
        assertTrue("(state.getBlock()) != Blocks.AIR.getDefaultState()" !in modOut, modOut)
        assertTrue("new net.minecraft.network.play.server.SEntityVelocityPacket(entity.getEntityId(), new net.minecraft.util.math.vector.Vector3d(0.0, 0.1, 0.0))" in modOut, modOut)
        assertTrue("new net.minecraft.network.play.server.SEntityEquipmentPacket(entity.getEntityId(), java.util.Collections.singletonList(" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.setRecipeRegistryName(recipe" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.getRecipeRegistryName(recipe)" in modOut, modOut)
        assertTrue("new com.example.b29.ModporterLegacyConfiguration((java.io.File) null)" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.BlockPlanks.typeOf(state)" in modOut, modOut)
        assertTrue("(armor).getDamageReduceAmount()" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.castCapability(cap, this)" in modOut, modOut)
        assertTrue("new net.minecraft.world.TrackedEntity(" in modOut, modOut)

        val textOut = Files.readString(pkgDir.resolve("B29CustomText.java"))
        assertTrue("public StringTextComponent copyRaw()" in textOut, textOut)

        val tpOut = Files.readString(pkgDir.resolve("B29Teleporter.java"))
        assertTrue("public net.minecraft.entity.Entity placeEntity(net.minecraft.entity.Entity entity, net.minecraft.world.server.ServerWorld modporterCurrentWorld, net.minecraft.world.server.ServerWorld modporterDestWorld, float yaw, java.util.function.Function<Boolean, net.minecraft.entity.Entity> modporterReposition)" in tpOut, tpOut)

        val compatOut = Files.readString(pkgDir.resolve("ModporterLegacyWorldCompat.java"))
        assertTrue("public static class VillagerProfession extends net.minecraftforge.registries.ForgeRegistryEntry<VillagerProfession>" in compatOut, compatOut)
        assertTrue("public final int x;" in compatOut && "public final int z;" in compatOut, compatOut)
        assertTrue("public static String[] getOreNames()" in compatOut, compatOut)

        val atOut = Files.readString(project.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("public net.minecraft.client.particle.FireworkParticle\$Spark" in atOut, atOut)
        assertTrue("public-f net.minecraft.client.audio.TickableSound field_147668_j # donePlaying" in atOut, atOut)
    }

    @Test
    fun `rewrites chunk getChunk isLoaded, 4-arg PlaceEvent, ItemMonsterPlacer spawn egg id, handlePerspective ForgeHooksClient, and optional join non-cast`(@TempDir tempDir: Path) {
        val project = tempDir.resolve("b30mod")
        val pkgDir = project.resolve("src/main/java/com/example/b30")
        Files.createDirectories(pkgDir)
        Files.writeString(project.resolve("build.gradle"), "dependencies { }")
        Files.writeString(
            pkgDir.resolve("B30Model.java"),
            """
            package com.example.b30;
            import net.minecraft.client.renderer.block.model.IBakedModel;
            import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
            import net.minecraftforge.client.ForgeHooksClient;
            import org.apache.commons.lang3.tuple.Pair;
            import javax.vecmath.Matrix4f;
            public abstract class B30Model implements IBakedModel {
                @Override
                public Pair<? extends IBakedModel, Matrix4f> handlePerspective(ItemCameraTransforms.TransformType t) {
                    return ForgeHooksClient.handlePerspective(this, t);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            pkgDir.resolve("B30Mod.java"),
            """
            package com.example.b30;
            import com.thirdparty.api.ApiHub;
            import com.thirdparty.api.IService;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.item.ItemMonsterPlacer;
            import net.minecraft.item.ItemStack;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumHand;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraftforge.common.util.BlockSnapshot;
            import net.minecraftforge.event.world.BlockEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.Optional;
            @Mod(modid = "b30", version = "1.0.0")
            @Optional.Interface(iface = "com.thirdparty.api.IService", modid = "thirdparty")
            public class B30Mod extends TileEntity {
                public void check(World world, BlockPos pos, BlockSnapshot snap, IBlockState state, EntityPlayer player, ItemStack stack) {
                    boolean loaded = world.getChunk(pos).isLoaded();
                    BlockEvent.PlaceEvent pe = new BlockEvent.PlaceEvent(snap, state, player, EnumHand.MAIN_HAND);
                    ResourceLocation id = ItemMonsterPlacer.getNamedIdFrom(stack);
                    ApiHub.joinNetwork(this);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165GradleBuildPass(null).apply(project).errors.isEmpty())
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())

        val modOut = Files.readString(pkgDir.resolve("B30Mod.java"))
        assertTrue("ModporterLegacyWorldCompat.isChunkLoaded(" in modOut, modOut)
        assertTrue("new BlockEvent.EntityPlaceEvent(snap, state, player)" in modOut || "new net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent(snap, state, player)" in modOut, modOut)
        assertTrue("ModporterLegacyWorldCompat.getSpawnEggEntityId(stack)" in modOut, modOut)
        assertTrue("ApiHub.joinNetwork(this);" in modOut, modOut)
        assertTrue("(com.thirdparty.api.IService)" !in modOut, modOut)

        val modelOut = Files.readString(pkgDir.resolve("B30Model.java"))
        assertTrue("ForgeHooksClient.handlePerspective(this, t, matrixStackIn);" in modelOut, modelOut)
        assertTrue(".getLeft()" !in modelOut, modelOut)
    }

    @Test
    fun `initializes uninitialized final fields in synthesized TileEntityType constructor`(@TempDir tempDir: Path) {
        val project = tempDir.resolve("tefinal")
        val pkgDir = project.resolve("src/main/java/com/example/tefinal")
        Files.createDirectories(pkgDir)
        Files.writeString(project.resolve("build.gradle"), "dependencies { }")
        Files.writeString(
            pkgDir.resolve("FinalFieldTile.java"),
            """
            package com.example.tefinal;
            import net.minecraft.tileentity.TileEntity;
            public class FinalFieldTile extends TileEntity {
                private final boolean dummy;
                private final int mode;
                private FinalFieldTile(boolean dummy, int mode) {
                    super();
                    this.dummy = dummy;
                    this.mode = mode;
                }
                public FinalFieldTile() {
                    this(false, 1);
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(project).errors.isEmpty())
        val apiResult = Forge1122To1165TypedApiPass(null).apply(project)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        val teOut = Files.readString(pkgDir.resolve("FinalFieldTile.java"))
        assertTrue("this.dummy = false;" in teOut, teOut)
        assertTrue("this.mode = 0;" in teOut, teOut)

        val compatProject = tempDir.resolve("cmdex")
        val cmdDir = compatProject.resolve("src/main/java/com/example/cmdex")
        Files.createDirectories(cmdDir)
        Files.writeString(compatProject.resolve("build.gradle"), "dependencies { }")
        Files.writeString(
            cmdDir.resolve("CmdHelperMod.java"),
            """
            package com.example.cmdex;
            import net.minecraft.command.CommandException;
            import net.minecraft.command.EntitySelector;
            import net.minecraft.command.ICommandSender;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.oredict.OreDictionary;
            @Mod(modid = "cmdex", version = "1.0.0")
            public class CmdHelperMod {
                public int[] find(ICommandSender s, String tok, Configuration cfg) {
                    try {
                        EntitySelector.matchEntities(s, tok, EntityPlayerMP.class);
                    } catch (CommandException ignored) {}
                    boolean ok = OreDictionary.doesOreNameExist("compat:item_1");
                    return cfg.get("cat", "tiers", new int[] { 10, 20, 30 }, "tiers").getIntList();
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(compatProject).errors.isEmpty())
        assertTrue(Forge1122To1165TypedApiPass(null).apply(compatProject).errors.isEmpty())
        val cmdCompatOut = Files.readString(cmdDir.resolve("ModporterLegacyCommands.java"))
        assertTrue("public static class CommandException extends RuntimeException" in cmdCompatOut, cmdCompatOut)
        val cfgCompatOut = Files.readString(cmdDir.resolve("ModporterLegacyConfiguration.java"))
        assertTrue("sb.append('\\n');" in cfgCompatOut, cfgCompatOut)
        assertFalse("sb.append(\"\\\\n\");" in cfgCompatOut, cfgCompatOut)
        val worldCompatOut = Files.readString(cmdDir.resolve("ModporterLegacyWorldCompat.java"))
        assertTrue("ResourceLocation.tryCreate(\"forge:\" + tagPath)" in worldCompatOut, worldCompatOut)
        Files.writeString(
            cmdDir.resolve("BaseLegacyTile.java"),
            """
            package com.example.cmdex;
            import net.minecraft.tileentity.TileEntity;
            public abstract class BaseLegacyTile extends TileEntity {
                public String getType() { return "base"; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            cmdDir.resolve("DelegatedTile.java"),
            """
            package com.example.cmdex;
            public class DelegatedTile extends BaseLegacyTile {
                public DelegatedTile() { this(false); }
                private DelegatedTile(boolean dummy) { super(); }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(compatProject).errors.isEmpty())
        val delegatedTileOut = Files.readString(cmdDir.resolve("DelegatedTile.java"))
        assertTrue("public net.minecraft.tileentity.TileEntityType<?> getType()" in delegatedTileOut, delegatedTileOut)
        assertTrue("return TYPE != null ? TYPE : super.getType();" in delegatedTileOut, delegatedTileOut)
        assertFalse("super.getLegacyTileType()" in delegatedTileOut, delegatedTileOut)
        Files.writeString(
            cmdDir.resolve("ClientPacket.java"),
            """
            package com.example.cmdex;
            import io.netty.buffer.ByteBuf;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import net.minecraftforge.fml.relauncher.Side;
            import net.minecraftforge.fml.relauncher.SideOnly;
            public class ClientPacket implements IMessage, IMessageHandler<ClientPacket, IMessage> {
                @Override public void fromBytes(ByteBuf buf) {}
                @Override public void toBytes(ByteBuf buf) {}
                @Override
                @SideOnly(Side.CLIENT)
                public IMessage onMessage(ClientPacket message, MessageContext ctx) {
                    message.render(net.minecraft.client.Minecraft.getInstance().world);
                    return null;
                }
                @SideOnly(Side.CLIENT)
                private void render(net.minecraft.client.multiplayer.WorldClient w) {}
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(compatProject).errors.isEmpty())
        val pktOut = Files.readString(cmdDir.resolve("ClientPacket.java"))
        assertTrue("public static void handle(" in pktOut, pktOut)
        val afterHandleIdx = pktOut.indexOf("public static void handle(")
        val beforeHandle = pktOut.substring(0, afterHandleIdx)
        assertFalse("@OnlyIn" in beforeHandle.lines().lastOrNull().orEmpty(), pktOut)
        assertFalse("@SideOnly" in pktOut, pktOut)
        assertTrue("DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () -> ModporterClientPacketHandler.run(message, ctx))" in pktOut, pktOut)
        assertTrue("private static final class ModporterClientPacketHandler" in pktOut, pktOut)
        assertFalse("private void render(" in pktOut, pktOut)
    }

    @Test
    fun `keeps ChunkDataEvent and ChunkEvent IChunk pos access uncast`() {
        val tempDir = Files.createTempDirectory(this.temp, "modporter-1122-to-1165-chunk-event")
        val sourceRoot = tempDir.resolve("src/main/java/com/example/chunk")
        Files.createDirectories(sourceRoot)
        Files.writeString(
            sourceRoot.resolve("ChunkEvents.java"),
            """
            package com.example.chunk;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraftforge.event.world.ChunkDataEvent;
            import net.minecraftforge.event.world.ChunkEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            public class ChunkEvents {
                @SubscribeEvent
                public void onSave(ChunkDataEvent.Save event) {
                    int cx = event.getChunk().getPos().x;
                    int cz = event.getChunk().z;
                    int px = event.getChunk().x;
                }
                @SubscribeEvent
                public void onLoad(ChunkEvent.Load event) {
                    Chunk full = event.getChunk();
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(sourceRoot.resolve("ChunkEvents.java"))
        assertTrue("event.getChunk().getPos().x" in out, out)
        assertTrue("event.getChunk().getPos().z" in out, out)
        val saveSection = out.substringAfter("onSave(").substringBefore("onLoad(")
        assertFalse("((net.minecraft.world.chunk.Chunk)" in saveSection, out)
        val loadSection = out.substringAfter("onLoad(")
        assertTrue("((net.minecraft.world.chunk.Chunk) (event.getChunk()))" in loadSection, out)
    }

    @Test
    fun `batch 31A generic guards, ATs, LWJGL OpenGlHelper Display Sphere, fluids, IMessage, BlockLog axis, BiomeColors, and Profiler`() {
        val tempDir = Files.createTempDirectory(this.temp, "modporter-1122-to-1165-batch31a")
        val src = tempDir.resolve("src/main/java/com/example/b31a")
        Files.createDirectories(src)
        Files.writeString(
            src.resolve("DisplayAndHelper.java"),
            """
            package com.example.b31a;
            import net.minecraft.block.BlockLog;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.OpenGlHelper;
            import net.minecraft.client.shader.Framebuffer;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemSword;
            import net.minecraft.potion.Potion;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.BiomeColorHelper;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import org.lwjgl.opengl.Display;
            import org.lwjgl.util.glu.Sphere;
            public abstract class DisplayAndHelper extends Item {
                private int displayWidth;
                private int displayHeight;
                public void checkDisplay(Minecraft mc, Framebuffer fb, World w) {
                    this.displayWidth = 10;
                    int a = this.displayHeight;
                    int b = mc.displayWidth;
                    int tex = fb.framebufferTexture;
                    int prog = OpenGlHelper.glCreateProgram();
                    OpenGlHelper.glUseProgram(prog);
                    OpenGlHelper.glDeleteProgram(prog);
                    int dw = Display.getWidth();
                    Sphere s = new Sphere();
                    s.setTextureFlag(false);
                    s.draw(1.0F, 12, 12);
                    GlStateManager.FogMode fm = GlStateManager.FogMode.EXP2;
                    boolean pe = w.profiler.profilingEnabled;
                    String last = w.profiler.getNameOfLastSection();
                    Potion p = Potion.getPotionFromResourceLocation("minecraft:speed");
                }
                public int getHeight(int x) { return this.displayHeight; }
                public int color(IBlockAccess access, BlockPos pos) { return BiomeColorHelper.getFoliageColorAtPos(access, pos); }
                public IBlockState rotateAxis(IBlockState st, BlockLog.EnumAxis ax) { return st.withProperty(BlockLog.LOG_AXIS, ax); }
                public void adjustDamage() { setMaxDamage(128); }
                public abstract IMessage process(MessageContext ctx);
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("RegItems.java"),
            """
            package com.example.b31a;
            import net.minecraft.item.Item;
            public class RegItems {
                public static final Item BLADE = new Item().setMaxDamage(32);
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val helperOut = Files.readString(src.resolve("DisplayAndHelper.java"))
        assertTrue("this.displayWidth = 10;" in helperOut, helperOut)
        assertTrue("int a = this.displayHeight;" in helperOut, helperOut)
        assertTrue("mc.getMainWindow().getWidth()" in helperOut, helperOut)
        assertTrue("public int getHeight(int x)" in helperOut && "Heightmap" !in helperOut, helperOut)
        assertTrue("ModporterLegacyLwjgl.OpenGlHelper.glCreateProgram()" in helperOut, helperOut)
        assertTrue("ModporterLegacyLwjgl.Display.getWidth()" in helperOut, helperOut)
        assertTrue("ModporterLegacyLwjgl.Sphere" in helperOut, helperOut)
        assertTrue("com.mojang.blaze3d.platform.GlStateManager.FogMode" in helperOut, helperOut)
        assertTrue("ModporterLegacyWorldCompat.isProfilingEnabled(" in helperOut, helperOut)
        assertTrue("ModporterLegacyWorldCompat.getProfilerSectionName(" in helperOut, helperOut)
        assertTrue("ModporterLegacyWorldCompat.getEffectByLocation(\"minecraft:speed\")" in helperOut, helperOut)
        assertTrue("ModporterLegacyWorldCompat.getFoliageColor(access, pos)" in helperOut, helperOut)
        assertTrue(".toAxis()" in helperOut, helperOut)
        assertTrue("public abstract Object process(" in helperOut, helperOut)
        assertTrue("ModporterModBusRegistrations.setItemMaxDamage(" in helperOut, helperOut)
        val regOut = Files.readString(src.resolve("RegItems.java"))
        assertTrue("ModporterModBusRegistrations.setItemMaxDamage(" in regOut, regOut)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_77699_b # maxDamage" in atCfg, atCfg)
        assertTrue("field_147617_g # framebufferTexture" in atCfg, atCfg)
        assertTrue("field_219915_i # currentSectionName" in atCfg, atCfg)
        assertTrue("field_219916_j # tickStarted" in atCfg, atCfg)
    }

    @Test
    fun `batch 31B-1 handles transitive sounds, GL14, blit int casts, Block Item Effect overrides, harvesters, fishEntity, and RenderLivingEvent Specials`() {
        val tempDir = Files.createTempDirectory(this.temp, "modporter-1122-to-1165-batch31b1")
        val src = tempDir.resolve("src/main/java/com/example/b31b1")
        Files.createDirectories(src)
        Files.writeString(
            src.resolve("BaseSound.java"),
            """
            package com.example.b31b1;
            import net.minecraft.client.audio.MovingSound;
            import net.minecraft.util.SoundCategory;
            import net.minecraft.util.SoundEvent;
            public class BaseSound extends MovingSound {
                public BaseSound(SoundEvent evt, SoundCategory cat) { super(evt, cat); }
                @Override public void update() { this.xPosF = 1.0F; this.donePlaying = true; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ChildSound.java"),
            """
            package com.example.b31b1;
            import net.minecraft.util.SoundCategory;
            import net.minecraft.util.SoundEvent;
            public class ChildSound extends BaseSound {
                public ChildSound(SoundEvent evt, SoundCategory cat) { super(evt, cat); }
                @Override public void update() { super.update(); this.yPosF = 2.0F; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomPotion.java"),
            """
            package com.example.b31b1;
            import net.minecraft.client.Minecraft;
            import net.minecraft.potion.Potion;
            import net.minecraft.potion.PotionEffect;
            public class CustomPotion extends Potion {
                protected CustomPotion(boolean bad, int color) { super(bad, color); }
                @Override public boolean hasStatusIcon() { return false; }
                @Override public void renderInventoryEffect(int x, int y, PotionEffect e, Minecraft mc) {}
                @Override public void renderHUDEffect(int x, int y, PotionEffect e, Minecraft mc, float a) {}
                public void initMods() { this.registerPotionAttributeModifier(null, "11111111-1111-1111-1111-111111111111", 0.1D, 2); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("PlantAndItem.java"),
            """
            package com.example.b31b1;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockLeaves;
            import net.minecraft.block.IGrowable;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.gui.FontRenderer;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.util.EnumHand;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraftforge.client.event.RenderLivingEvent;
            import net.minecraftforge.common.IShearable;
            import net.minecraftforge.event.AttachCapabilitiesEvent;
            import org.lwjgl.opengl.GL11;
            public abstract class PlantAndItem extends GuiScreen {
                public static final Block B = new Block(Material.LEAVES) {
                    @Override public Item getItemDropped(IBlockState s, java.util.Random r, int f) { return null; }
                };
                public static class MyTile extends TileEntity {
                    @Override public void handleUpdateTag(NBTTagCompound tag) { super.handleUpdateTag(tag); }
                }
                public static class MyBlock extends Block implements IGrowable, IShearable {
                    public MyBlock() { super(Material.ROCK); }
                    @Override public boolean isShearable(ItemStack st, IBlockAccess w, BlockPos p) { return true; }
                    @Override public boolean canGrow(World w, BlockPos p, IBlockState s, boolean c) { return true; }
                    @Override public boolean canUseBonemeal(World w, java.util.Random r, BlockPos p, IBlockState s) { return true; }
                    @Override public void grow(World w, java.util.Random r, BlockPos p, IBlockState s) {}
                    public void dropStart(EntityPlayer p) { this.harvesters.set(p); }
                }
                public static class MyItem extends Item {
                    @Override public boolean itemInteractionForEntity(ItemStack st, EntityPlayer p, EntityLivingBase t, EnumHand h) { return true; }
                }
                public void gui(float fx, float fy, EntityPlayer p, RenderLivingEvent.Specials.Post<EntityLivingBase> evt) {
                    GL11.glBlendFunc(GL11.GL_CONSTANT_ALPHA, GL11.GL_ONE_MINUS_CONSTANT_ALPHA);
                    this.drawTexturedModalRect(fx, fy, 0, 0, 16, 16);
                    this.drawString(this.mc.fontRenderer, "hi", 1, 2, -1);
                    for (GuiButton btn : this.buttonList) { btn.drawButton(this.mc, 0, 0, 0F); }
                    Object hook = p.fishEntity;
                    double ex = evt.getX();
                }
                public void cap(AttachCapabilitiesEvent<Object> e) { int n = e.getCapabilities().size(); }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val childOut = Files.readString(src.resolve("ChildSound.java"))
        assertTrue("public void tick()" in childOut && "super.tick();" in childOut, childOut)
        assertTrue("super.y = 2.0F;" in childOut, childOut)
        val potionOut = Files.readString(src.resolve("CustomPotion.java"))
        assertTrue("addAttributesModifier(" in potionOut && "AttributeModifier.Operation.byId(2)" in potionOut, potionOut)
        assertTrue("DisplayEffectsScreen<?>" in potionOut && "AbstractGui gui" in potionOut, potionOut)
        val pOut = Files.readString(src.resolve("PlantAndItem.java"))
        assertTrue("org.lwjgl.opengl.GL14.GL_CONSTANT_ALPHA" in pOut, pOut)
        assertTrue("blit(" in pOut && "(int) (fx)" in pOut, pOut)
        assertTrue("AbstractGui.drawString(" in pOut, pOut)
        assertTrue("for (net.minecraft.client.gui.widget.Widget btn : this.buttons)" in pOut, pOut)
        assertTrue("p.fishingBobber" in pOut, pOut)
        assertTrue("evt.getEntity().getPosX()" in pOut, pOut)
        assertTrue("RenderLivingEvent.Post<LivingEntity, net.minecraft.client.renderer.entity.model.EntityModel<LivingEntity>>" in pOut, pOut)
        assertTrue("ActionResultType itemInteractionForEntity(" in pOut && "ActionResultType.SUCCESS" in pOut, pOut)
        assertTrue("public boolean isShearable(ItemStack st, net.minecraft.world.World w" in pOut, pOut)
        assertTrue("public boolean canGrow(net.minecraft.world.IBlockReader w" in pOut, pOut)
        assertTrue("ModporterLegacyWorldCompat.BLOCK_HARVESTERS.set(p)" in pOut, pOut)
        assertTrue("super.handleUpdateTag(state, tag);" in pOut, pOut)
        assertTrue("e.getCapabilities().size()" in pOut, pOut)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_147668_j # donePlaying" in atCfg, atCfg)
    }

    @Test
    fun `batch 31B-2 handles audio, model chests signs, IRegistry, loot conditions functions properties, save listeners, and events`() {
        val tempDir = Files.createTempDirectory(this.temp, "modporter-1122-to-1165-batch31b2")
        val src = tempDir.resolve("src/main/java/com/example/b31b2")
        Files.createDirectories(src)
        Files.writeString(
            src.resolve("ModEntry.java"),
            """
            package com.example.b31b2;
            import net.minecraft.block.BlockChest;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.ai.EntityAIFindEntityNearestPlayer;
            import net.minecraft.tileentity.TileEntityBed;
            import net.minecraft.tileentity.TileEntityFlowerPot;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.Mod.InstanceFactory;
            import net.minecraftforge.fml.common.versioning.ArtifactVersion;
            import net.minecraftforge.fml.common.versioning.VersionParser;
            @Mod("b31b2")
            public class ModEntry {
                @InstanceFactory
                public static ModEntry create() { return new ModEntry(); }
                public void check(BlockChest.Type t, TileEntityBed bed, TileEntityFlowerPot pot, EntityLiving mob) {
                    ArtifactVersion v = VersionParser.parseVersionReference("b31b2@[1.0,)");
                    Object goal = new EntityAIFindEntityNearestPlayer(mob);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("AudioAndModels.java"),
            """
            package com.example.b31b2;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.audio.SoundHandler;
            import net.minecraft.client.audio.SoundManager;
            import net.minecraft.client.model.ModelChest;
            import net.minecraft.client.model.ModelLargeChest;
            import net.minecraft.client.model.ModelSign;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.VertexBufferUploader;
            import net.minecraft.client.renderer.block.model.IBakedModel;
            import net.minecraft.client.renderer.block.model.ModelResourceLocation;
            import net.minecraft.util.registry.IRegistry;
            import net.minecraftforge.client.event.ModelBakeEvent;
            import net.minecraftforge.client.event.sound.SoundLoadEvent;
            import net.minecraftforge.client.model.ModelLoaderRegistry;
            import paulscode.sound.SoundSystem;
            import paulscode.sound.libraries.ChannelLWJGLOpenAL;
            public class AudioAndModels {
                public void audio(SoundLoadEvent event, SoundHandler handler) {
                    SoundManager mgr = handler.sndManager;
                    SoundSystem sys = mgr.sndSystem;
                    if (event.getManager() == Minecraft.getInstance().getSoundHandler().sndManager) {
                        sys.pause("x");
                    }
                    handler.playDelayedSound(null, 5);
                    ChannelLWJGLOpenAL ch = null;
                }
                public void models(ModelBakeEvent evt, BufferBuilder buf) throws ModelLoaderRegistry.LoaderException {
                    VertexBufferUploader up = new VertexBufferUploader();
                    up.draw(buf);
                    ModelChest c = new ModelLargeChest();
                    ModelSign s = new ModelSign();
                    IRegistry<ModelResourceLocation, IBakedModel> reg = evt.getModelRegistry();
                    reg.putObject(null, null);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("LootAndWorld.java"),
            """
            package com.example.b31b2;
            import com.google.gson.JsonDeserializationContext;
            import com.google.gson.JsonElement;
            import com.google.gson.JsonObject;
            import com.google.gson.JsonSerializationContext;
            import java.util.Random;
            import net.minecraft.entity.Entity;
            import net.minecraft.item.ItemStack;
            import net.minecraft.realms.RealmsBridge;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.world.MinecraftException;
            import net.minecraft.world.storage.ISaveHandler;
            import net.minecraft.world.storage.ThreadedFileIOBase;
            import net.minecraft.world.storage.loot.ILootContainer;
            import net.minecraft.world.storage.loot.LootContext;
            import net.minecraft.world.storage.loot.conditions.LootCondition;
            import net.minecraft.world.storage.loot.conditions.LootConditionManager;
            import net.minecraft.world.storage.loot.functions.LootFunction;
            import net.minecraft.world.storage.loot.functions.LootFunctionManager;
            import net.minecraft.world.storage.loot.properties.EntityProperty;
            import net.minecraft.world.storage.loot.properties.EntityPropertyManager;
            import net.minecraftforge.common.crafting.IIngredientFactory;
            import net.minecraftforge.event.GameRuleChangeEvent;
            import net.minecraftforge.event.terraingen.InitNoiseGensEvent;
            import net.minecraftforge.event.world.BlockEvent;
            import net.minecraftforge.event.world.GetCollisionBoxesEvent;
            import net.minecraftforge.fml.common.registry.IThrowableEntity;
            public class LootAndWorld {
                public static class MyCond implements LootCondition {
                    @Override public boolean testCondition(Random r, LootContext c) { return true; }
                    public static class Serializer extends LootCondition.Serializer<MyCond> {
                        public Serializer() { super(new ResourceLocation("b31b2:c"), MyCond.class); }
                        @Override public void serialize(JsonObject j, MyCond v, JsonSerializationContext ctx) {}
                        @Override public MyCond deserialize(JsonObject j, JsonDeserializationContext ctx) { return new MyCond(); }
                    }
                }
                public static class MyFn extends LootFunction {
                    protected MyFn(LootCondition[] c) { super(c); }
                    @Override public ItemStack apply(ItemStack s, Random r, LootContext c) { return s; }
                    public static class Serializer extends LootFunction.Serializer<MyFn> {
                        public Serializer() { super(new ResourceLocation("b31b2:f"), MyFn.class); }
                        @Override public void serialize(JsonObject j, MyFn v, JsonSerializationContext ctx) {}
                        @Override public MyFn deserialize(JsonObject j, JsonDeserializationContext ctx, LootCondition[] c) { return new MyFn(c); }
                    }
                }
                public void useAll(LootCondition[] conds, Random rand, LootContext ctx, ISaveHandler sh, IThrowableEntity te) throws MinecraftException {
                    LootConditionManager.registerCondition(new MyCond.Serializer());
                    LootFunctionManager.registerFunction(new MyFn.Serializer());
                    boolean ok = LootConditionManager.testAllConditions(conds, rand, ctx) && conds[0].testCondition(rand, ctx);
                    EntityPropertyManager.registerProperty(null);
                    ThreadedFileIOBase.getThreadedIOInstance();
                    sh.checkSessionLock();
                    new RealmsBridge().switchToRealms(null);
                    Object s1 = new LootFunctionManager.Serializer();
                    Object s2 = new LootConditionManager.Serializer();
                    Object n1 = InitNoiseGensEvent.Context.class;
                    Object e1 = BlockEvent.HarvestDropsEvent.class;
                    Object e2 = GetCollisionBoxesEvent.class;
                    Object e3 = GameRuleChangeEvent.class;
                    Object f1 = IIngredientFactory.class;
                    Object c1 = ILootContainer.class;
                    Object p1 = EntityProperty.class;
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val entryOut = Files.readString(src.resolve("ModEntry.java"))
        assertTrue("@InstanceFactory" !in entryOut, entryOut)
        assertTrue("NearestAttackableTargetGoal<>(" in entryOut && "PlayerEntity.class, true" in entryOut, entryOut)
        assertTrue("BedTileEntity" in entryOut && "ModporterLegacyWorldCompat.TileEntityFlowerPot" in entryOut, entryOut)
        assertTrue("ModporterLegacyBlockEnums.LegacyChestType" in entryOut, entryOut)
        val audioOut = Files.readString(src.resolve("AudioAndModels.java"))
        assertTrue("ModporterLegacyAudio.getSoundManager(handler)" in audioOut, audioOut)
        assertTrue("ModporterLegacyAudio.getSoundManager(event.getManager())" in audioOut, audioOut)
        assertTrue("handler.playDelayed(null, 5)" in audioOut, audioOut)
        assertTrue("ModporterLegacyLwjgl.VertexBufferUploader" in audioOut, audioOut)
        assertTrue("ModporterLegacyModels.ModelChest" in audioOut && "ModporterLegacyModels.ModelSign" in audioOut, audioOut)
        assertTrue("ModporterLegacyRegistries.wrapMap(" in audioOut, audioOut)
        val lootOut = Files.readString(src.resolve("LootAndWorld.java"))
        assertTrue("implements ModporterLegacyWorldCompat.LegacyLootCondition" in lootOut, lootOut)
        assertTrue("extends ModporterLegacyWorldCompat.LegacyLootFunction" in lootOut, lootOut)
        assertTrue("extends ModporterLegacyWorldCompat.LegacyLootConditionSerializer<MyCond>" in lootOut, lootOut)
        assertTrue("extends ModporterLegacyWorldCompat.LegacyLootFunctionSerializer<MyFn>" in lootOut, lootOut)
        assertTrue("ModporterLegacyWorldCompat.testLootCondition(conds[0], rand, ctx)" in lootOut, lootOut)
        assertTrue("ModporterLegacyWorldCompat.LegacyLootConditionManager.registerCondition(" in lootOut, lootOut)
        assertTrue("ModporterLegacyWorldCompat.LegacyLootFunctionManager.registerFunction(" in lootOut, lootOut)
        assertTrue(Files.exists(src.resolve("ModporterLegacyAudio.java")))
        assertTrue(Files.exists(src.resolve("ModporterLegacyVersioning.java")))
    }

    @Test
    fun `batch 31C handles ModelRenderer, RenderSystem fogMode, lightmap, mouse focus, ITickable, BlockItem, capability LazyOptional, and RecipeBookGui`() {
        val tempDir = Files.createTempDirectory(this.temp, "modporter-1122-to-1165-batch31c")
        val src = tempDir.resolve("src/main/java/com/example/b31c")
        Files.createDirectories(src)
        Files.writeString(
            src.resolve("ClientUiAndModel.java"),
            """
            package com.example.b31c;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockLog;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiYesNo;
            import net.minecraft.client.gui.GuiYesNoCallback;
            import net.minecraft.client.gui.inventory.GuiContainer;
            import net.minecraft.client.gui.recipebook.GuiRecipeBook;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.client.model.ModelRenderer;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.client.renderer.texture.TextureMap;
            import net.minecraft.client.renderer.texture.TextureUtil;
            import net.minecraft.client.settings.GameSettings;
            import net.minecraft.client.settings.KeyBinding;
            import net.minecraft.entity.Entity;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemBlock;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.util.EnumParticleTypes;
            import net.minecraft.util.ITickable;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.translation.I18n;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraftforge.client.event.TextureStitchEvent;
            import net.minecraftforge.common.capabilities.CapabilityDispatcher;
            import net.minecraftforge.fml.client.config.GuiUtils;
            public class ClientUiAndModel {
                public static class MyRendererPart extends ModelRenderer {
                    public MyRendererPart(ModelBase m, String name) {
                        super(m, name);
                        this.isHidden = true;
                    }
                    @Override public void render(float scale) {
                        if (!this.isHidden) {
                            float ox = this.offsetX;
                            ((ModelRenderer) null).render(scale);
                        }
                    }
                }
                public interface ITickSub extends ITickable {}
                public static class TickImpl implements ITickSub {
                    @Override public void update() {}
                }
                public static class LogBlock extends BlockLog {
                    public Object item() {
                        ItemBlock ib = new ItemBlock(this) {
                            @Override public int getMetadata(int damage) { return damage; }
                        };
                        ib.setHasSubtypes(true);
                        return ib;
                    }
                }
                public void useAll(Minecraft mc, GuiRecipeBook rb, BufferBuilder buf, TextureStitchEvent.Pre ev, TextureMap map, IBlockState st, World w, BlockPos pos, SoundEvent se, KeyBinding kb, NBTTagCompound nbt, CapabilityDispatcher disp, Entity ent) {
                    GlStateManager.setFog(GlStateManager.FogMode.LINEAR);
                    TextureUtil.deleteTexture(1);
                    buf.putColorMultiplier(1f, 1f, 1f, 4);
                    float ao = st.getAmbientOcclusionLightValue();
                    mc.entityRenderer.disableLightmap();
                    if (mc.inGameHasFocus) { mc.mouseHelper.ungrabMouseCursor(); mc.inGameHasFocus = false; }
                    double rx = mc.getRenderManager().renderPosX;
                    Object opt = GameSettings.Options.REALMS_NOTIFICATIONS;
                    boolean rn = mc.gameSettings.getOptionOrdinalValue(GameSettings.Options.REALMS_NOTIFICATIONS);
                    String txt = I18n.translateToLocalFormatted("key.a", "b");
                    KeyBinding.setKeyBindState(kb.getKeyCode(), false);
                    ResourceLocation sn = se.getSoundName();
                    int sz = nbt.getSize();
                    Enum<?> p = EnumParticleTypes.BLOCK_DUST;
                    TextureAtlasSprite sp = ev.getMap().registerSprite(new ResourceLocation("b31c:a"));
                    String icon = sp.getIconName();
                    TextureAtlasSprite ex = map.getTextureExtry("x");
                    GuiUtils.drawGradientRect(0, 1, 2, 3, 4, 5, 6);
                    rb.func_194303_a(10, 10, mc, false, null);
                    rb.render(1, 2, 3F);
                    Object ax = LogBlock.EnumAxis.X;
                    float lb = w.getLightBrightness(pos);
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("ClientUiAndModel.java"))
        assertTrue("super(m);" in out, out)
        assertTrue("this.showModel = !(true);" in out, out)
        assertTrue("public float offsetX;" in out, out)
        assertTrue("ModporterLegacyModels.renderModelPart(" in out, out)
        assertTrue("public void tick()" in out, out)
        assertTrue("new net.minecraft.item.BlockItem(this, new net.minecraft.item.Item.Properties())" in out, out)
        assertTrue("setHasSubtypes" !in out, out)
        assertTrue("RenderSystem.fogMode(" in out, out)
        assertTrue("GlStateManager.deleteTexture(1)" in out, out)
        assertTrue("ModporterLegacyModels.putColorMultiplier(" in out, out)
        assertTrue("getAmbientOcclusionLightValue(net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO)" in out, out)
        assertTrue("getLightTexture().disableLightmap()" in out, out)
        assertTrue("mouseHelper.isMouseGrabbed()" in out && "mc.mouseHelper.ungrabMouse();" in out, out)
        assertTrue("ModporterLegacyWorldCompat.getRenderPosX(" in out, out)
        assertTrue("net.minecraft.client.AbstractOption.REALMS_NOTIFICATIONS" in out && "mc.gameSettings.realmsNotifications" in out, out)
        assertTrue("new net.minecraft.util.text.TranslationTextComponent(\"key.a\", \"b\").getString()" in out, out)
        assertTrue("KeyBinding.setKeyBindState(kb.getKey(), false)" in out, out)
        assertTrue("se.getName()" in out && "nbt.size()" in out && "ParticleTypes.BLOCK" in out, out)
        assertTrue("ModporterLegacyModels.registerAndGetSprite(" in out && "sp.getName().toString()" in out && "ModporterLegacyModels.getTextureEntry(" in out, out)
        assertTrue("GuiUtils.drawGradientRect((new com.mojang.blaze3d.matrix.MatrixStack()).getLast().getMatrix()" in out, out)
        assertTrue("rb.init(10, 10, mc, false, null)" in out && "rb.render(new com.mojang.blaze3d.matrix.MatrixStack(), 1, 2, 3F)" in out, out)
        assertTrue("ModporterLegacyBlockEnums.BlockLogEnumAxis.X" in out, out)
        assertTrue("ModporterLegacyWorldCompat.getLightBrightness(w, pos)" in out, out)
    }

    @Test
    fun `batch 31D handles ClientPlayerEntity posY, Entity getName I18n, Goal fields, AiSit, shootingEntity guard, Fluid place drain, Block getRenderLayer, and GuiContainer overrides`() {
        val tempDir = temp.resolve("batch-31d")
        val src = tempDir.resolve("src/main/java/com/example/b31d")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("B31dAll.java"),
            """
            package com.example.b31d;

            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.inventory.GuiContainer;
            import net.minecraft.client.model.ModelBiped;
            import net.minecraft.client.renderer.ActiveRenderInfo;
            import net.minecraft.client.renderer.BlockModelRenderer;
            import net.minecraft.client.renderer.block.model.IBakedModel;
            import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
            import net.minecraft.client.resources.I18n;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.ai.EntityAINearestAttackableTarget;
            import net.minecraft.entity.ai.EntityAIWander;
            import net.minecraft.entity.passive.EntityTameable;
            import net.minecraft.inventory.Container;
            import net.minecraft.item.Item;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.network.datasync.DataSerializers;
            import net.minecraft.pathfinding.NodeProcessor;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.BlockRenderLayer;
            import net.minecraft.util.EntitySelectors;
            import net.minecraft.util.EnumParticleTypes;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraftforge.fluids.BlockFluidClassic;
            import net.minecraftforge.fluids.FluidStack;
            import org.lwjgl.opengl.GLContext;
            import com.google.common.base.Predicate;
            import com.google.common.base.Predicates;

            public class B31dAll {
                private static final Predicate<Entity> TARGETS = Predicates.and(EntitySelectors.NOT_SPECTATING, EntitySelectors.IS_ALIVE, new Predicate<Entity>() {
                    @Override public boolean apply(Entity e) { return e.canBeCollidedWith(); }
                });

                public static class MyFluid extends BlockFluidClassic {
                    public MyFluid() { super(null, Material.WATER); }
                    @Override public int place(World world, BlockPos pos, FluidStack stack, boolean doPlace) { return 0; }
                }

                public static class MyTile extends TileEntity {
                    @Override public void setWorld(World w) { super.setWorld(w); }
                    public NBTTagCompound saveMe() { return writeToNBT(new NBTTagCompound()); }
                }

                public static class MyMob extends EntityLiving {
                    public EntityLivingBase shootingEntity;
                    public MyMob(World w) { super(w); }
                    @Override public String getName() { return I18n.format("ent.b31d"); }
                    @Override public boolean getIsInvulnerable() { return true; }
                    public byte getType() { return 2; }
                    public byte check() { return getType(); }
                    public void setOwner(EntityLivingBase e) { this.shootingEntity = e; }
                }

                public static class MyTame extends EntityTameable {
                    public MyTame(World w) { super(w); }
                    @Override protected void initEntityAI() {
                        this.aiSit = new net.minecraft.entity.ai.EntityAISit(this);
                        this.tasks.addTask(1, this.aiSit);
                        if (this.aiSit != null) this.aiSit.setSitting(true);
                    }
                }

                public static class MyTarget extends EntityAINearestAttackableTarget<EntityLivingBase> {
                    public MyTarget(net.minecraft.entity.EntityCreature c) { super(c, EntityLivingBase.class, false); }
                    @Override public boolean shouldExecute() { return this.entity != null && this.targetEntity != null; }
                }

                public static class MyWander extends EntityAIWander {
                    public MyWander(net.minecraft.entity.EntityCreature c) { super(c, 1.0D); }
                    @Override public boolean shouldContinueExecuting() { return !this.entity.getNavigator().noPath(); }
                }

                public static class MyGui extends GuiContainer {
                    public MyGui(Container c) { super(c); }
                    @Override protected boolean isPointInRegion(int rx, int ry, int rw, int rh, int px, int py) { return super.isPointInRegion(rx, ry, rw, rh, px, py); }
                    @Override protected boolean hasClickedOutside(int x, int y, int l, int t) { return super.hasClickedOutside(x, y, l, t, 0); }
                }

                public static class MyBtn extends GuiButton {
                    public MyBtn(int id, int x, int y, String t) { super(id, x, y, t); }
                    @Override public void playPressSound(net.minecraft.client.audio.SoundHandler sh) { super.playPressSound(sh); }
                }

                public void useAll(World w, BlockPos pos, NodeProcessor np, BlockModelRenderer bmr, IBakedModel m, ModelBiped biped) {
                    Block anon = new Block(Material.ROCK) {
                        @Override public BlockRenderLayer getBlockLayer() { return BlockRenderLayer.CUTOUT; }
                    };
                    double py = Minecraft.getMinecraft().player.posY;
                    Object ds = DataSerializers.FACING;
                    Object fmt = DefaultVertexFormats.OLDMODEL_POSITION_TEX_NORMAL;
                    float rx = ActiveRenderInfo.getRotationX();
                    biped.bipedRightArm.render(0.0625F);
                    w.spawnAlwaysVisibleParticle(EnumParticleTypes.BLOCK_CRACK.getParticleID(), 0, 0, 0, 0, 0, 0, 1);
                    np.getPathNodeType(w, 0, 0, 0);
                    long s = Minecraft.getMinecraft().world.getSeed();
                    boolean g = GLContext.getCapabilities().OpenGL20;
                    bmr.renderModelBrightnessColor(m, 1f, 1f, 1f, 1f);
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("B31dAll.java"))
        assertTrue("super.setWorldAndPos(w, this.pos);" in out, out)
        assertTrue("return write(new CompoundNBT());" in out, out)
        assertTrue("return new net.minecraft.util.text.TranslationTextComponent(\"ent.b31d\");" in out || "StringTextComponent(" in out, out)
        assertTrue("public boolean isInvulnerable()" in out, out)
        assertTrue("public byte getModEntityType()" in out && "return getModEntityType();" in out, out)
        assertTrue("this.shootingEntity = e;" in out && "setShooter" !in out, out)
        assertTrue("protected net.minecraft.entity.ai.goal.SitGoal aiSit;" in out && "this.setSitting(true)" in out, out)
        assertTrue("this.goalOwner != null && this.nearestTarget != null" in out, out)
        assertTrue("!this.creature.getNavigator().noPath()" in out, out)
        assertTrue("double modporterD_px, double modporterD_py" in out, out)
        assertTrue("int modporterMouseButton" in out, out)
        assertTrue("public void playDownSound(" in out && "super.playDownSound(sh)" in out, out)
        assertTrue("Minecraft.getInstance().player.getPosY()" in out, out)
        assertTrue("DataSerializers.DIRECTION" in out, out)
        assertTrue("DefaultVertexFormats.POSITION_TEX_COLOR_NORMAL" in out, out)
        assertTrue("ModporterLegacyModels.getActiveRenderRotationX()" in out, out)
        assertTrue("ModporterLegacyModels.renderModelPart(biped.bipedRightArm" in out, out)
        assertTrue("ModporterLegacyWorldCompat.spawnAlwaysVisibleParticle(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.getPathNodeType(" in out, out)
        assertTrue("(Object) (Minecraft.getInstance().world)" in out, out)
        assertTrue("GLContext.getCapabilities()" in out, out)
        assertTrue("ModporterLegacyModels.renderModelBrightnessColor(" in out, out)
    }

    @Test
    fun `batch 31E rewrites SpriteRenderer ctors MultiPartEntityPart ModelBase capture renderOutlines entity fields and ClippingHelper`() {
        val modelSrc = """
            package com.example.mod;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.MultiPartEntityPart;
            import net.minecraft.entity.ai.EntityAIBase;
            import net.minecraft.entity.ai.attributes.RangedAttribute;
            import net.minecraft.entity.projectile.EntityArrow;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.renderer.RenderGlobal;
            import net.minecraft.client.renderer.culling.ClippingHelper;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.client.renderer.entity.RenderLiving;
            import net.minecraft.client.renderer.entity.RenderSnowball;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.item.Item;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.world.World;
            import net.minecraftforge.client.event.RenderPlayerEvent;

            public class Batch31EEntity extends EntityLiving {
                public Batch31EEntity(World worldIn) { super(worldIn); }
                public void check(Entity other, Vec3d a, Vec3d b) {
                    Vec3d pv = this.getPositionVector();
                    this.getEntityData();
                    this.dismountEntity(other);
                    double dist = this.getDistance(1.0D, 2.0D, 3.0D);
                    int dim = this.dimension;
                    Object jh = this.jumpHelper;
                    if (dim > 0) this.setSize(1.0F, 2.0F);
                    this.world.rayTraceBlocks(a, b, true);
                    MultiPartEntityPart part = new MultiPartEntityPart(null, "head", 1.0F, 1.0F);
                    BlockPos p = new BlockPos(part);
                    Iterable<BlockPos> boxes = BlockPos.getAllInBox(p, p);
                    new ClippingHelper();
                    RenderGlobal.drawSelectionBoundingBox(new AxisAlignedBB(p), 1F, 1F, 1F, 1F);
                }
                public void onEvt(RenderPlayerEvent.Pre evt) {
                    double x = evt.getX();
                    Object attr = new RangedAttribute(null, "mod.attr", 1.0D, 0.0D, 2.0D).setDescription("Attr");
                }
            }
            class Batch31EGoal<T extends EntityLiving> extends EntityAIBase {
                public T taskOwner;
                @Override public boolean shouldExecute() { return this.taskOwner.dimension == 0; }
            }
            class Batch31EModel extends ModelBase {
                @Override public void setRotationAngles(float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch, float scaleFactor, Entity entityIn) {}
                @Override public void render(Entity entityIn, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch, float scale) {
                    double px = entityIn.posX;
                    float f = limbSwing;
                }
            }
            class Batch31ERender extends RenderLiving<Batch31EEntity> {
                public Batch31ERender(RenderManager mgr) { super(mgr, null, 0.5F); }
                @Override public void doRender(Batch31EEntity e, double x, double y, double z, float yaw, float pt) {
                    if (this.renderOutlines && this.setScoreTeamColor(e)) { this.unsetScoreTeamColor(); }
                }
                @Override protected net.minecraft.util.ResourceLocation getEntityTexture(Batch31EEntity e) { return null; }
            }
            class Batch31ESpriteRender extends RenderSnowball<Batch31EEntity> {
                public Batch31ESpriteRender(RenderManager mgr, Item item, net.minecraft.client.renderer.RenderItem ri) { super(mgr, item, ri); }
            }
            class Batch31EArrow extends EntityArrow {
                public Batch31EArrow(World w) { super(w); }
                @Override protected void onHit(net.minecraft.util.math.RayTraceResult res) { super.onHit(res); }
                @Override protected net.minecraft.item.ItemStack getArrowStack() { return net.minecraft.item.ItemStack.EMPTY; }
            }
            class Batch31EScreen extends GuiScreen {
                public void draw(TextureAtlasSprite sprite) {
                    this.allowUserInput = true;
                    this.drawTexturedModalRect(10, 20, sprite, 16, 16);
                }
            }
        """.trimIndent()
        val tempDir = temp.resolve("batch-31e")
        val src = tempDir.resolve("src/main/java/com/example/mod")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(src.resolve("Batch31EEntity.java"), modelSrc)
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("Batch31EEntity.java"))
        assertTrue("getPositionVec()" in out, out)
        assertTrue("getPersistentData()" in out, out)
        assertTrue("ModporterLegacyWorldCompat.dismountEntity(" in out, out)
        assertTrue("Math.sqrt(" in out && "getDistanceSq(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.dimensionId(" in out, out)
        assertTrue("getJumpController()" in out, out)
        assertTrue("RayTraceContext.FluidMode.ANY" in out, out)
        assertTrue("(part).getPosition()" in out, out)
        assertTrue("((java.lang.Iterable<net.minecraft.util.math.BlockPos>) BlockPos.getAllInBox(" in out, out)
        assertTrue("ModporterLegacyModels.createClippingHelper()" in out, out)
        assertTrue("ModporterLegacyModels.drawSelectionBoundingBox(" in out, out)
        assertTrue("0.0D" in out, out)
        assertTrue("modporterLastEntity" in out && "this.modporterLastLimbSwing" in out, out)
        assertTrue("super(mgr, ri)" in out, out)
        assertTrue("super.onImpact(res)" in out, out)
        assertTrue("blit(" in out, out)
        assertTrue("setScoreTeamColor" !in out && "unsetScoreTeamColor" !in out && "renderOutlines" !in out, out)
    }

    @Test
    fun `batch 31F rewrites VertexFormat, Particle interpPos and Factory, RenderSystem fog, MoveHelper anon, MultiPart array, BindTexture bool, and ContainerScreen AT`() {
        val srcCode = """
            package com.example.b31f;
            import java.nio.FloatBuffer;
            import java.util.EnumMap;
            import java.util.Map;
            import net.minecraft.block.BlockLiquid;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.entity.AbstractClientPlayer;
            import net.minecraft.client.gui.inventory.GuiCrafting;
            import net.minecraft.client.model.ModelRenderer;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.particle.ParticleSmokeNormal;
            import net.minecraft.client.renderer.ActiveRenderInfo;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.GlStateManager.TexGen;
            import net.minecraft.client.renderer.OpenGlHelper;
            import net.minecraft.client.renderer.entity.RenderLiving;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
            import net.minecraft.client.renderer.vertex.VertexFormat;
            import net.minecraft.client.renderer.vertex.VertexFormatElement;
            import net.minecraft.client.resources.IResource;
            import net.minecraft.client.settings.KeyBinding;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.MultiPartEntityPart;
            import net.minecraft.entity.ai.EntityMoveHelper;
            import net.minecraft.entity.player.InventoryPlayer;
            import net.minecraft.init.SoundEvents;
            import net.minecraft.util.BlockRenderLayer;
            import net.minecraft.util.MouseHelper;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import org.lwjgl.input.Mouse;

            public class B31FAll extends EntityLiving {
                private MultiPartEntityPart[] parts = new MultiPartEntityPart[1];
                public static final VertexFormat FMT = new VertexFormat();
                public static final VertexFormatElement EL = new VertexFormatElement(2, VertexFormatElement.EnumType.FLOAT, VertexFormatElement.EnumUsage.UV, 2);
                static { FMT.addElement(EL); }
                public B31FAll(World w) {
                    super(w);
                    this.moveHelper = new EntityMoveHelper(this) {
                        public double checkX() { return this.entity.posX; }
                    };
                }
                public void testAll(IBlockState st, BlockPos pos, FloatBuffer buf, ModelRendererCustom mr) {
                    double px = this.parts[0].posX;
                    this.getLookHelper().setLookDirection(1.0D, 2.0D, 3.0D);
                    GlStateManager.setFogStart(1.0F);
                    GlStateManager.setFogEnd(2.0F);
                    GlStateManager.setFogDensity(0.5F);
                    GlStateManager.glTexParameteri(1, 2, 3);
                    GlStateManager.getFloat(1, buf);
                    GlStateManager.enableTexGenCoord(TexGen.S);
                    boolean g = OpenGlHelper.openGL14;
                    int dx = Mouse.getDX();
                    MouseHelper mh = new MouseHelper();
                    KeyBinding.setKeyBindState(1, true);
                    double ix = Particle.interpPosX;
                    SoundEvent snd = SoundEvents.MUSIC_NETHER;
                    float lh = BlockLiquid.getBlockLiquidHeight(st, this.world, pos);
                    float lp = BlockLiquid.getLiquidHeightPercent(2);
                    boolean fbo = Minecraft.getMinecraft().gameSettings.fboEnable;
                    Minecraft.getMinecraft().gameSettings.fboEnable = true;
                    Minecraft.getMinecraft().entityRenderer.setupCameraTransform(1.0F, 0);
                    float pv = Minecraft.getMinecraft().getRenderManager().playerViewY;
                    IBlockState vs = ActiveRenderInfo.getBlockStateAtEntityViewpoint(this.world, this, 1.0F);
                    Object pf = new ParticleSmokeNormal.Factory();
                    Map<BlockRenderLayer, BufferBuilder> m = new EnumMap<>(BlockRenderLayer.class);
                    EnumMap<BlockRenderLayer, BufferBuilder> m2 = new EnumMap<>(BlockRenderLayer.class);
                    mr.isHidden = false;
                }
            }
            class ModelRendererCustom extends ModelRenderer {
                public ModelRendererCustom() { super(null); }
            }
            class SpriteCustom extends TextureAtlasSprite {
                public SpriteCustom(String s) { super(s); }
                @Override public void loadSpriteFrames(IResource res, int mip) throws java.io.IOException {}
            }
            class GuiCraftCustom extends GuiCrafting {
                public GuiCraftCustom(InventoryPlayer inv, World w) { super(inv, w); this.inventorySlots = null; }
            }
            class RenderCustom extends RenderLiving<B31FAll> {
                public RenderCustom(RenderManager rm) { super(rm, null, 0.5F); }
                @Override public void doRender(B31FAll e, double x, double y, double z, float yaw, float pt) {
                    if (!this.bindEntityTexture(e)) return;
                    x += 1.0D;
                }
                @Override protected ResourceLocation getEntityTexture(B31FAll e) { return null; }
            }
        """.trimIndent()
        val tempDir = temp.resolve("batch-31f")
        val src = tempDir.resolve("src/main/java/com/example/b31f")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(src.resolve("B31FAll.java"), srcCode)
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("B31FAll.java"))
        assertTrue("this.parts[0].getPosX()" in out, out)
        assertTrue("this.mob.getPosX()" in out, out)
        assertTrue("VertexFormatElement.Type.FLOAT" in out && "VertexFormatElement.Usage.UV" in out, out)
        assertTrue("ModporterLegacyModels.appendVertexFormatElement(FMT, EL);" in out, out)
        assertTrue("setLookPosition(1.0D, 2.0D, 3.0D)" in out, out)
        assertTrue("RenderSystem.fogStart(1.0F)" in out && "RenderSystem.fogEnd(2.0F)" in out && "RenderSystem.fogDensity(0.5F)" in out, out)
        assertTrue("RenderSystem.texParameter(1, 2, 3)" in out, out)
        assertTrue("GlStateManager.getMatrix(1, buf)" in out, out)
        assertTrue("com.mojang.blaze3d.platform.GlStateManager.TexGen.S" in out, out)
        assertTrue("ModporterLegacyLwjgl.OpenGlHelper.openGL14" in out && "ModporterLegacyLwjgl.Mouse.getDX()" in out, out)
        assertTrue("MouseHelper(net.minecraft.client.Minecraft.getInstance())" in out, out)
        assertTrue("InputMappings.getInputByCode(1, 0)" in out, out)
        assertTrue("getProjectedView().x" in out, out)
        assertTrue("SoundEvents.MUSIC_NETHER_NETHER_WASTES" in out, out)
        assertTrue("getFluidState().getActualHeight(this.world, pos)" in out && "9.0F" in out, out)
        assertTrue("getActiveRenderInfo().getBlockAtCamera()" in out, out)
        assertTrue("dummyAnimatedSprite()" in out, out)
        assertTrue("new java.util.HashMap<>()" in out && "Map<RenderType, BufferBuilder>" in out && "java.util.HashMap<RenderType, BufferBuilder>" in out, out)
        assertTrue("mr.showModel = !(false)" in out, out)
        assertTrue("ModporterLegacyModels.bindEntityTexture(" in out, out)
        assertTrue("double x = 0.0D;" in out && "final double x = 0.0D;" !in out, out)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_147002_h # container" in atCfg, atCfg)
    }

    @Test
    fun `batch 31G handles GL normalize fog, lightmap, frustum, TE secondary ctors, FluidTank, projectile onHit, WalkNodeProcessor, and ATs`() {
        val srcCode = """
            package com.example.b31g;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockChest;
            import net.minecraft.block.BlockPressurePlate;
            import net.minecraft.block.BlockTallGrass;
            import net.minecraft.block.SoundType;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.particle.ParticleBreaking;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.Vector3d;
            import net.minecraft.client.renderer.culling.Frustum;
            import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
            import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.ai.attributes.AttributeModifier;
            import net.minecraft.entity.projectile.EntityThrowable;
            import net.minecraft.init.Blocks;
            import net.minecraft.init.Items;
            import net.minecraft.pathfinding.PathNodeType;
            import net.minecraft.pathfinding.WalkNodeProcessor;
            import net.minecraft.stats.StatList;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityChest;
            import net.minecraft.tileentity.TileEntitySign;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.EnumParticleTypes;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.RayTraceResult;
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.Biome;
            import net.minecraftforge.common.util.EnumHelper;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fluids.FluidTank;
            import net.minecraftforge.fluids.BlockFluidClassic;
            import java.nio.FloatBuffer;
            public class B31GAll extends WalkNodeProcessor {
                private final Frustum frustum = new Frustum();
                public static final BlockChest.Type CUSTOM_CHEST = EnumHelper.addEnum(BlockChest.Type.class, "CUSTOM", new Class[0], new Object[0]);
                public static final BlockPressurePlate.Sensitivity CUSTOM_SENS = EnumHelper.addSensitivity("CUSTOM");
                public void testOps(World w, BlockPos pos, IBlockAccess iba, FloatBuffer buf, TileEntity te, TileEntityChest chest, TileEntitySign sign, AttributeModifier mod, AxisAlignedBB bb) {
                    GlStateManager.enableNormalize();
                    GlStateManager.disableNormalize();
                    GlStateManager.glFog(1, buf);
                    Minecraft.getMinecraft().entityRenderer.enableLightmap();
                    Minecraft.getMinecraft().entityRenderer.disableLightmap();
                    this.frustum.setPosition(1.0D, 2.0D, 3.0D);
                    float lid = chest.prevLidAngle + chest.lidAngle;
                    int lines = sign.signText.length;
                    boolean sameOp = mod.getOperation() != 1;
                    double sq = te.getDistanceSq(1.0D, 2.0D, 3.0D);
                    double bsq = pos.distanceSqToCenter(1.0D, 2.0D, 3.0D);
                    Block b = Blocks.MAGMA;
                    w.spawnAlwaysVisibleParticle(EnumParticleTypes.WATER_BUBBLE.getParticleID(), 0, 0, 0, 0, 0, 0);
                    Biome bio = iba.getBiome(pos);
                    Vector3d v = new Vector3d();
                    v.x = 1.0D;
                    RayTraceResult r = new RayTraceResult(new Vec3d(0, 0, 0), EnumFacing.UP, pos);
                    AxisAlignedBB next = bb.setMaxY(2.0D);
                    int fmeta = BlockTallGrass.EnumType.FERN.getMeta();
                    Object rdr = TileEntityRendererDispatcher.instance.getRenderer(TileEntityChest.class);
                    Object stat = StatList.FLOWER_POTTED;
                    PathNodeType t1 = this.getPathNodeTypeRaw(w, 1, 2, 3);
                    t1 = this.checkNeighborBlocks(w, 1, 2, 3, t1);
                    FluidTank ft = new FluidTank(null, 1000);
                }
                static class CustomChest extends BlockChest {
                    public CustomChest(BlockChest.Type t) { super(t); }
                }
                static class CustomPlate extends BlockPressurePlate {
                    public CustomPlate(Material m, Sensitivity s) { super(m, s); }
                }
                static class CustomTe extends TileEntity {
                    public CustomTe(int extra) { }
                }
                static class CustomFluid extends BlockFluidClassic {
                    public CustomFluid(Fluid f, Material m) { super(f, m); }
                    public Object copyStack() { return stack.copy(); }
                }
                static class CustomTank extends FluidTank {
                    public CustomTank(int cap) { super(null, cap); this.tile = null; }
                }
                static class CustomShot extends EntityThrowable {
                    public CustomShot(World w) { super(w); }
                    @Override protected void onImpact(RayTraceResult r) { }
                    public void trigger(RayTraceResult r) { onHit(r); }
                }
                static class CustomBreak extends ParticleBreaking {
                    public CustomBreak(World w, double x, double y, double z) { super(w, x, y, z, Items.APPLE, 0); }
                }
                static class CustomChestTesr extends TileEntitySpecialRenderer<TileEntityChest> {
                    public Object tex(int stage) { return DESTROY_STAGES[stage]; }
                }
            }
        """.trimIndent()
        val tempDir = temp.resolve("batch-31g")
        val src = tempDir.resolve("src/main/java/com/example/b31g")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(src.resolve("B31GAll.java"), srcCode)
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("B31GAll.java"))
        assertTrue("GL11.glEnable(org.lwjgl.opengl.GL11.GL_NORMALIZE)" in out, out)
        assertTrue("GL11.glDisable(org.lwjgl.opengl.GL11.GL_NORMALIZE)" in out, out)
        assertTrue("GL11.glFogfv(1, buf)" in out, out)
        assertTrue("getLightTexture().enableLightmap()" in out && "getLightTexture().disableLightmap()" in out, out)
        assertTrue("ModporterLegacyModels.createClippingHelper()" in out, out)
        assertTrue("setCameraPosition(1.0D, 2.0D, 3.0D)" in out, out)
        assertTrue("getOperation().getId() != 1" in out, out)
        assertTrue("te.getPos().distanceSq(1.0D, 2.0D, 3.0D, true)" in out, out)
        assertTrue("pos.distanceSq(1.0D, 2.0D, 3.0D, true)" in out, out)
        assertTrue("Blocks.MAGMA_BLOCK" in out, out)
        assertTrue("spawnAlwaysVisibleParticle(" in out && "getParticleID" !in out, out)
        assertTrue("ModporterLegacyWorldCompat.getBiome(iba, pos)" in out, out)
        assertTrue("import javax.vecmath.Vector3d;" in out, out)
        assertTrue("new net.minecraft.util.math.BlockRayTraceResult(" in out, out)
        assertTrue("ModelBakery.DESTROY_STAGES.get(stage)" in out, out)
        assertTrue("Stats.POT_FLOWER" in out, out)
        assertTrue("WalkNodeProcessor.func_237238_b_(" in out && "WalkNodeProcessor.getSurroundingDanger(" in out, out)
        assertTrue("new FluidTank(1000)" in out, out)
        assertTrue("ModporterLegacyBlockEnums.registerChestType(" in out, out)
        assertTrue("((net.minecraft.block.PressurePlateBlock.Sensitivity) null)" in out, out)
        assertTrue("super(s," in out, out)
        assertTrue("super(TYPE);" in out, out)
        assertTrue("onImpact(r);" in out, out)
        assertTrue("new net.minecraft.item.ItemStack(Items.APPLE)" in out, out)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_145986_n # prevLidAngle" in atCfg && "field_145915_a # signText" in atCfg, atCfg)
    }

    @Test
    fun `batch 31H handles BlockLog LOG_AXIS, ConfigRemapper APIs, PlantType switch, VineBlock, FallingBlock, CriterionInstance, and LayerRenderer callers`() {
        val srcCode = """
            package com.example.b31h;
            import static net.minecraft.block.BlockLog.LOG_AXIS;
            import com.google.gson.JsonDeserializationContext;
            import com.google.gson.JsonObject;
            import net.minecraft.advancements.ICriterionTrigger;
            import net.minecraft.advancements.PlayerAdvancements;
            import net.minecraft.advancements.criterion.CriterionInstance;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockFalling;
            import net.minecraft.block.BlockLog;
            import net.minecraft.block.BlockVine;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.multiplayer.WorldClient;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.OpenGlHelper;
            import net.minecraft.client.renderer.entity.RenderLiving;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.client.renderer.entity.layers.LayerRenderer;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.client.renderer.texture.TextureMap;
            import net.minecraft.command.CommandBase;
            import net.minecraft.command.ICommandSender;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.entity.projectile.EntityThrowable;
            import net.minecraft.init.SoundEvents;
            import net.minecraft.item.ItemBlock;
            import net.minecraft.item.ItemLead;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.EnumHand;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.chunk.storage.AnvilChunkLoader;
            import net.minecraftforge.common.EnumPlantType;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.FluidTank;
            import java.util.Map;
            public class B31HAll extends EntityLiving {
                public B31HAll(World w) { super(w); }
                public void checkOps(World w, WorldClient wc, BlockPos pos, EnumPlantType pt, TextureMap tm, EntityPlayer p, Entity e, NBTTagCompound nbt, SoundEvent snd, Block block) {
                    int tex2 = OpenGlHelper.GL_TEXTURE2;
                    SoundEvent ev = SoundEvents.ENTITY_ITEMFRAME_PLACE;
                    Configuration cfg = new Configuration();
                    String qn = cfg.getCategory("general").getQualifiedName();
                    cfg.removeCategory(cfg.getCategory("general"));
                    Map<String, TextureAtlasSprite> m = tm.mapRegisteredSprites;
                    wc.getSkyColor(e, 0.5F);
                    AnvilChunkLoader.readWorldEntity(nbt, w, false);
                    boolean attached = ItemLead.attachToFence(p, w, pos);
                    String txt = CommandBase.getChatComponentFromNthArg(null, new String[]{"a"}, 0).getUnformattedText();
                    double speed = this.getAttributeMap().getAttributeInstance(SWIM_SPEED).getAttributeValue();
                    switch (pt) {
                        case Beach: break;
                        default: break;
                    }
                }
                static class CustomLog extends BlockLog {
                    public IBlockState check(IBlockState st, EnumFacing f) {
                        return st.getValue(LOG_AXIS) != EnumFacing.Axis.Y ? st.withProperty(LOG_AXIS, BlockLog.EnumAxis.fromFacingAxis(f.getAxis())) : st;
                    }
                }
                static class CustomFall extends BlockFalling {
                    public CustomFall(Material m) { super(m); fallInstantly = false; }
                    public boolean isFall() { return !fallInstantly; }
                }
                static class CustomVine extends BlockVine {
                    public CustomVine() { }
                }
                static class CustomTank extends FluidTank {
                    public CustomTank(int cap) { super(cap); this.tile = null; }
                    @Override public boolean canFillFluidType(FluidStack f) { return canFill(); }
                }
                static class CustomBubble extends EntityThrowable {
                    public CustomBubble(World w) { super(w); }
                    @Override protected void entityInit() { super.entityInit(); }
                    public void hit() { inGround = true; }
                    @Override protected void onImpact(net.minecraft.util.math.RayTraceResult r) { }
                }
                static abstract class BaseTrigger<T extends CriterionInstance> implements ICriterionTrigger<T> {
                    @Override public void addListener(PlayerAdvancements a, ICriterionTrigger.Listener<T> l) { }
                    @Override public void removeListener(PlayerAdvancements a, ICriterionTrigger.Listener<T> l) { }
                    @Override public void removeAllListeners(PlayerAdvancements a) { }
                }
                static class ConcreteTrigger extends BaseTrigger<CriterionInstance> {
                    public static final ResourceLocation ID = new ResourceLocation("b31h", "test");
                    @Override public ResourceLocation getId() { return ID; }
                    @Override public CriterionInstance deserializeInstance(JsonObject j, JsonDeserializationContext ctx) { return new CriterionInstance(ID); }
                }
                static class CustomGui extends GuiScreen {
                    public void closeOther(CustomGui other) { other.mc = this.mc; other.onGuiClosed(); }
                }
                static class CustomLayer implements LayerRenderer<B31HAll> {
                    public CustomLayer(boolean flag) { }
                    @Override public void doRenderLayer(B31HAll e, float a, float b, float c, float d, float f, float g, float h) { }
                    @Override public boolean shouldCombineTextures() { return false; }
                }
                static class CustomRender extends RenderLiving<B31HAll> {
                    public CustomRender(RenderManager rm) {
                        super(rm, null, 0.5F);
                        CustomLayer l = new CustomLayer(true);
                        this.addLayer(l);
                    }
                    public void drawOther(B31HAll e, double x, double y, double z, float yaw, float pt) { doRender(e, x, y, z, yaw, pt); }
                    @Override protected ResourceLocation getEntityTexture(B31HAll e) { return null; }
                }
            }
        """.trimIndent()
        val tempDir = temp.resolve("batch-31h")
        val src = tempDir.resolve("src/main/java/com/example/b31h")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(src.resolve("B31HAll.java"), srcCode)
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("B31HAll.java"))
        assertTrue("RotatedPillarBlock.AXIS" in out && "LOG_AXIS" !in out, out)
        assertTrue("OpenGlHelper.GL_TEXTURE2" in out, out)
        assertTrue("SoundEvents.ENTITY_ITEM_FRAME_PLACE" in out, out)
        assertTrue("ModporterLegacyModels.getMapRegisteredSprites(tm)" in out, out)
        assertTrue("wc.getSkyColor((e).getPosition(), 0.5F)" in out, out)
        assertTrue("LeadItem.bindPlayerMobs(p, w, pos).isSuccessOrConsume()" in out, out)
        assertTrue("createInstanceIfAbsent(" in out && "ForgeMod.SWIM_SPEED.get()" in out, out)
        assertTrue("PlantType.BEACH.equals(pt)" in out, out)
        assertTrue("protected static boolean fallInstantly = false;" in out, out)
        assertTrue("super(net.minecraft.block.AbstractBlock.Properties.create(net.minecraft.block.material.Material.TALL_PLANTS)" in out, out)
        assertTrue("public void setTileEntity(" in out && "isFluidValid(" in out, out)
        assertTrue("super.registerData()" !in out && "protected boolean inGround = false;" in out, out)
        assertTrue("ConditionArrayParser" in out && "EntityPredicate.AndPredicate.ANY_AND) {" in out, out)
        assertTrue("other.minecraft" in out && "other.onClose();" in out, out)
        assertTrue("new CustomLayer(((net.minecraft.client.renderer.entity.IEntityRenderer) (this)), true)" in out, out)
        assertTrue("render(e, yaw, pt," in out, out)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("field_94252_e # mapUploadedSprites" in atCfg && "field_230706_i_ # minecraft" in atCfg, atCfg)
    }

    @Test
    fun `batch 31I handles LegacyMaterial, ItemSeeds, PathFinder, BlockItem block guards, and world compat helpers`(@TempDir temp: Path) {
        val srcCode = """
            package com.example.b31i;
            import java.util.List;
            import java.util.Random;
            import javax.annotation.Nullable;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockLog;
            import net.minecraft.block.SoundType;
            import net.minecraft.block.material.MapColor;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.material.MaterialLiquid;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Gui;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.renderer.RenderGlobal;
            import net.minecraft.client.renderer.RenderItem;
            import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
            import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
            import net.minecraft.client.util.ITooltipFlag;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityCreature;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.ai.EntityAIAttackMelee;
            import net.minecraft.entity.ai.EntityAIAvoidEntity;
            import net.minecraft.entity.ai.EntityAINearestAttackableTarget;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.entity.player.InventoryPlayer;
            import net.minecraft.inventory.ContainerWorkbench;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemArmor;
            import net.minecraft.item.ItemBlock;
            import net.minecraft.item.ItemFood;
            import net.minecraft.item.ItemSeeds;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.network.play.server.SPacketSpawnPosition;
            import net.minecraft.pathfinding.NodeProcessor;
            import net.minecraft.pathfinding.Path;
            import net.minecraft.pathfinding.PathFinder;
            import net.minecraft.pathfinding.PathPoint;
            import net.minecraft.server.management.PreYggdrasilConverter;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.EnumHand;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.RayTraceResult;
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            import net.minecraft.world.WorldServer;
            import net.minecraft.world.gen.NoiseGeneratorSimplex;
            import net.minecraftforge.common.PlantType;
            import net.minecraftforge.event.entity.player.PlayerInteractEvent;
            import net.minecraftforge.event.world.BlockEvent;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fluids.FluidTank;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.renderer.BufferBuilder;
            public class B31IAll {
                static class CustomMat extends Material {
                    public CustomMat(MapColor c) { super(c); }
                    @Override public boolean blocksLight() { return false; }
                }
                public static final Material TAR = new MaterialLiquid(MapColor.BLACK);
                public static final Material SLUDGE = new CustomMat(MapColor.DIRT).setReplaceable();
                static class BaseLog extends BlockLog {
                    public BaseLog() { super(); }
                }
                static class SubLog extends BaseLog {
                    public SubLog() {
                        super();
                        this.setSoundType(SoundType.WOOD);
                    }
                    @Override public IBlockState getStateForPlacement(World w, BlockPos p, EnumFacing f, float hx, float hy, float hz, int m, EntityLivingBase pl) {
                        return getStateForPlacement(w, p, f, hx, hy, hz, m, pl);
                    }
                    public IBlockState getRotated(IBlockState s) {
                        int k = 0;
                        switch (s.getValue(LOG_AXIS)) {
                            case X: k = 1; break;
                            case NONE: k = 3; break;
                        }
                        return s.withProperty(LOG_AXIS, EnumFacing.Axis.X);
                    }
                    public ItemBlock customItem() {
                        return new ItemBlock(this) {
                            @Override public void addInformation(ItemStack st, @Nullable World w, List<String> tips, ITooltipFlag f) {
                                tips.add("Info: " + this.block.getTranslationKey());
                            }
                        };
                    }
                }
                static class CustomEnumItemBlock extends ItemBlock {
                    public static CustomEnumItemBlock create(Block block) { return new CustomEnumItemBlock(block); }
                    protected CustomEnumItemBlock(Block block) { super(block); }
                }
                static class CustomSeeds extends ItemSeeds {
                    public CustomSeeds(Block crops, Block soil) { super(crops, soil); }
                    @Override public PlantType getPlantType(IBlockAccess w, BlockPos p) { return PlantType.Crop; }
                    @Override public IBlockState getPlant(IBlockAccess w, BlockPos p) { return null; }
                }
                static class CustomFood extends ItemFood {
                    public CustomFood() { super(2, 0.4F, false); }
                    @Override protected void onFoodEaten(ItemStack s, World w, EntityPlayer p) { super.onFoodEaten(s, w, p); }
                }
                static class CustomArmor extends ItemArmor {
                    public CustomArmor(ArmorMaterial m, EntityEquipmentSlot s) { super(m, 0, s); }
                    public int slotIdx() { return this.armorType.getIndex(); }
                }
                static class CustomPathFinder extends PathFinder {
                    private final NodeProcessor proc;
                    public CustomPathFinder(NodeProcessor p) { super(p); this.proc = p; }
                    @Override public Path findPath(IBlockAccess w, EntityLiving e, BlockPos pos, float max) {
                        this.proc.init(w, e);
                        PathPoint s = this.proc.getStart();
                        PathPoint t = this.proc.getPathPointToCoords(pos.getX(), pos.getY(), pos.getZ());
                        s.totalPathDistance = 0.0F;
                        s.distanceToNext = s.distanceManhattan(t);
                        s.distanceToTarget = s.distanceToNext;
                        s.cost = 1.0F;
                        PathPoint[] opts = new PathPoint[4];
                        int n = this.proc.findPathOptions(opts, s, t, max);
                        return new Path(new PathPoint[] { s });
                    }
                }
                static class CustomWorkbench extends ContainerWorkbench {
                    public CustomWorkbench(InventoryPlayer inv, World w, BlockPos pos) { super(inv, w, pos); }
                }
                static class CustomParticle extends Particle {
                    protected CustomParticle(World w, double x, double y, double z) { super(w, x, y, z); }
                    @Override public void renderParticle(BufferBuilder buf, Entity entityIn, float pt, float rx, float rz, float ryz, float rxy, float rxz) {
                        double d = entityIn.getDistanceSq(0, 0, 0);
                    }
                }
                static class CustomTesr extends TileEntitySpecialRenderer<TileEntity> {
                    @Override public void setRendererDispatcher(TileEntityRendererDispatcher d) { super.setRendererDispatcher(d); }
                    @Override public void render(TileEntity te, double x, double y, double z, float pt, int stage, float alpha) {
                        float a = alpha;
                    }
                }
                public void misc(WorldServer ws, EntityPlayer pl, BlockPos pos, AxisAlignedBB bb, ItemStack st, RenderItem ri, EntityCreature mob, NoiseGeneratorSimplex simplex) {
                    ws.getPersistentChunkIterable(ws.getPlayerChunkMap().getChunkIterator());
                    int op = ws.getBlockLightOpacity(pos);
                    boolean inMat = ws.isMaterialInBB(bb, Material.WATER);
                    boolean sf = pl.isSpawnForced(0);
                    SPacketSpawnPosition pkt = new SPacketSpawnPosition(pos);
                    int heal = st.getItem().getHealAmount(st);
                    boolean b3d = ri.shouldRenderItemIn3D(st);
                    RenderGlobal.drawSelectionBoundingBox(0, 0, 0, 1, 1, 1, 1, 1, 1, 1);
                    String owner = PreYggdrasilConverter.convertMobOwnerIfNeeded(ws.getMinecraftServer(), "test");
                    double nv = simplex.getValue(1.0D, 2.0D);
                    FluidTank ft = new FluidTank((Fluid) null, 0, 1000);
                    RayTraceResult rr = new RayTraceResult(pl, Vec3d.ZERO);
                    Minecraft.getInstance().ingameGUI.setOverlayMessage("hi", false);
                    boolean ind = Minecraft.getInstance().gameSettings.attackIndicator == 1;
                    boolean spec = Minecraft.getInstance().playerController.isSpectator();
                    EntityAINearestAttackableTarget.Sorter sorter = new EntityAINearestAttackableTarget.Sorter(mob);
                    new EntityAIAvoidEntity<EntityLivingBase>(mob, EntityLivingBase.class, e -> true, 6.0F, 1.0D, 1.2D);
                    new EntityAIAttackMelee(mob, 1.0D, false) {
                        protected void checkAndPerformAttack(EntityLivingBase e, double d) { this.attackTick = 20; }
                    };
                }
            }
        """.trimIndent()
        val tempDir = temp.resolve("batch-31i")
        val src = tempDir.resolve("src/main/java/com/example/b31i")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(src.resolve("B31IAll.java"), srcCode)
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("B31IAll.java"))
        assertTrue("extends net.minecraft.block.material.Material" !in out && "LegacyMaterial" in out, out)
        assertTrue("createLiquidMaterial(" in out && ").toMaterial()" in out, out)
        assertTrue("new CustomEnumItemBlock(block)" in out && "super(block," in out, out)
        assertTrue("implements net.minecraftforge.common.IPlantable" in out && "super(crops, new net.minecraft.item.Item.Properties()" in out, out)
        assertTrue("super.onFoodEaten" !in out, out)
        assertTrue("getEquipmentSlot().getIndex()" in out || "this.slot.getIndex()" in out, out)
        assertTrue("getHealAmount(st.getItem(), st)" in out, out)
        assertTrue("super(p, 200)" in out && "getNewPath(" in out && "accumulatedCost" in out && "costToTarget" in out && "totalCost" in out && "setPathPointCost(" in out && "func_224757_c(" in out && "createPath(" in out, out)
        assertTrue("IWorldPosCallable.of(" in out, out)
        assertTrue("final net.minecraft.entity.Entity entityIn = renderInfo.getRenderViewEntity();" in out, out)
        assertTrue("float alpha = 1.0F;" in out, out)
        assertTrue("swingCooldown = 20;" in out, out)
        assertTrue("simplex.noiseAt(" !in out && "simplex.getValue(1.0D, 2.0D)" in out, out)
        assertTrue("EntityRayTraceResult(" in out && "SWorldSpawnChangedPacket pkt = new net.minecraft.network.play.server.SWorldSpawnChangedPacket(pos, 0.0F)" in out && "SSpawnPositionPacket" !in out && "drawBoundingBox(" in out, out)
        assertTrue("AttackIndicatorStatus.CROSSHAIR" in out && "GameType.SPECTATOR" in out && "EntityPredicates.IS_LIVING_ALIVE" in out, out)
        assertTrue("return super.getStateForPlacement(context);" in out, out)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("func_223491_f()Ljava/lang/Iterable; # getLoadedChunksIterable" in atCfg, atCfg)
        assertTrue("field_234037_i_ # swingCooldown" in atCfg, atCfg)
    }

    @Test
    fun `batch 31J upgrades fluids, block matchers, gamerules, tool fields, loot helpers, and HopperTileEntity`() {
        val srcCode = """
            package com.example.b31j;

            import com.google.common.base.Predicate;
            import com.google.common.collect.ImmutableList;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockFence;
            import net.minecraft.block.BlockRotatedPillar;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.block.state.pattern.BlockMatcher;
            import net.minecraft.client.Minecraft;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.ai.EntityAIAvoidEntity;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.entity.projectile.EntityFishHook;
            import net.minecraft.init.Blocks;
            import net.minecraft.inventory.IInventory;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.ItemTool;
            import net.minecraft.nbt.CompressedStreamTools;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.potion.Potion;
            import net.minecraft.potion.PotionEffect;
            import net.minecraft.stats.StatList;
            import net.minecraft.tileentity.TileEntityHopper;
            import net.minecraft.util.EntitySelectors;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.TextComponentString;
            import net.minecraft.world.GameRules;
            import net.minecraft.world.World;
            import net.minecraft.world.WorldServer;
            import net.minecraft.world.biome.BiomeProvider;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.storage.loot.LootContext;
            import net.minecraft.world.storage.loot.LootEntry;
            import net.minecraft.world.storage.loot.LootPool;
            import net.minecraft.world.storage.loot.RandomValueRange;
            import net.minecraftforge.common.IPlantable;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fluids.FluidRegistry;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.FluidUtil;
            import net.minecraftforge.fluids.capability.IFluidHandler;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import java.io.File;
            import java.util.List;
            import java.util.Random;

            public class B31JAll {
                public static final Fluid CUSTOM_FLUID = new Fluid("sample_fluid", new ResourceLocation("b31j:blocks/s"), new ResourceLocation("b31j:blocks/f")) {
                    @Override public String getUnlocalizedName(FluidStack stack) { return this.getUnlocalizedName(); }
                }.setDensity(1000);
                public static final ImmutableList<Predicate<IBlockState>> MATCHERS = ImmutableList.of(BlockMatcher.forBlock(Blocks.STONE));

                public static class CustomHopper extends TileEntityHopper {
                    @Override public String getName() { return "custom"; }
                }
                public static class CustomTool extends ItemTool {
                    protected CustomTool(Item.ToolMaterial mat) { super(mat, java.util.Collections.emptySet()); }
                    public float dmg() { return this.attackDamage; }
                    public Item.ToolMaterial mat() { return this.toolMaterial; }
                }
                public static class OwnArmorHolder implements IInventory {
                    private final net.minecraft.inventory.EntityEquipmentSlot armorType = null;
                    public Object getArmorSlot() { return this.armorType; }
                    @Override public int getSizeInventory() { return 0; }
                    @Override public boolean isEmpty() { return true; }
                    @Override public ItemStack getStackInSlot(int index) { return ItemStack.EMPTY; }
                    @Override public ItemStack decrStackSize(int index, int count) { return ItemStack.EMPTY; }
                    @Override public ItemStack removeStackFromSlot(int index) { return ItemStack.EMPTY; }
                    @Override public void setInventorySlotContents(int index, ItemStack stack) {}
                    @Override public int getInventoryStackLimit() { return 0; }
                    @Override public void markDirty() {}
                    @Override public boolean isUsableByPlayer(EntityPlayer player) { return false; }
                    @Override public void openInventory(EntityPlayer player) {}
                    @Override public void closeInventory(EntityPlayer player) {}
                    @Override public boolean isItemValidForSlot(int index, ItemStack stack) { return false; }
                    @Override public int getField(int id) { return 0; }
                    @Override public void setField(int id, int value) {}
                    @Override public int getFieldCount() { return 0; }
                    @Override public void clear() {}
                    @Override public String getName() { return "inv"; }
                    @Override public boolean hasCustomName() { return false; }
                    @Override public net.minecraft.util.text.ITextComponent getDisplayName() { return new TextComponentString(""); }
                }
                public static class CustomPillar extends BlockRotatedPillar {
                    protected CustomPillar() { super(Material.WOOD); }
                    public IBlockState testAxis() { return this.getDefaultState().withProperty(AXIS, net.minecraft.block.BlockLog.EnumAxis.Y); }
                }
                public void misc(World w, BlockPos pos, Chunk chunk, EntityPlayer player, EntityFishHook bobber, EntityLiving mob, MessageContext ctx, LootPool pool, LootEntry entry, LootContext lctx, PotionEffect pe, File file, NBTTagCompound tag, List<ItemStack> out, Random rand) throws Exception {
                    GameRules.ValueType vt = GameRules.ValueType.BOOLEAN_VALUE;
                    player.sendMessage(new TextComponentString("ok"));
                    player.addStat(StatList.RECORD_PLAYED);
                    player.addExperience(5);
                    boolean netOk = ctx.getServerHandler() != null;
                    boolean spawnOk = mob.getCanSpawnHere();
                    int h = chunk.getHeight(pos);
                    int h2 = chunk.getHeight(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE, pos);
                    RandomValueRange r = pool.getRolls();
                    entry.addLoot(out, rand, lctx);
                    int wt = entry.getEffectiveWeight(1.0F);
                    net.minecraft.entity.Entity le = lctx.getLootedEntity();
                    String dur = Potion.getPotionDurationString(pe, 1.0F);
                    CompressedStreamTools.safeWrite(tag, file);
                    EntityPlayer ang = bobber.getAngler();
                    IFluidHandler fh = FluidUtil.getFluidHandler(w, pos, EnumFacing.UP);
                    long seed = w.getWorldInfo().getSeed();
                    boolean solid = w.getBlockState(pos).isTopSolid();
                    w.notifyNeighborsRespectDebug(pos, Blocks.STONE, false);
                    Object prov = w.provider;
                    new EntityAIAvoidEntity<EntityLivingBase>(null, EntityLivingBase.class, e -> true, 6.0F, 1.0D, 1.2D, EntitySelectors.CAN_AI_TARGET);
                }
            }
        """.trimIndent()
        val tempDir = temp.resolve("batch-31j")
        val src = tempDir.resolve("src/main/java/com/example/b31j")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(src.resolve("B31JAll.java"), srcCode)
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("B31JAll.java"))
        assertTrue("ModporterLegacyFluids.LegacyFluid" in out, out)
        assertTrue("toGuavaPredicate(" in out, out)
        assertTrue("super();" in out && "super(tileEntityTypeIn);" !in out, out)
        assertTrue("this.getAttackDamage()" in out && "this.getTier()" in out, out)
        assertTrue("OwnArmorHolder" in out && "this.armorType" in out && "getEquipmentSlot" !in out, out)
        assertTrue(".toAxis()" !in out && "Direction.Axis.Y" in out, out)
        assertTrue("LegacyGameRuleValueType" in out, out)
        assertTrue("Util.DUMMY_UUID" in out && "Stats.PLAY_RECORD" in out && "giveExperiencePoints(5)" in out, out)
        assertTrue("ctx.getSender() != null" in out && ("mob.isNotColliding(mob.world)" in out || "getCanSpawnHere(mob)" in out) && "getChunkHeight(" in out, out)
        assertTrue("asRandomValueRange(" in out && "addLootFromEntry(" in out && "getLootEntryEffectiveWeight(" in out, out)
        assertTrue("LootParameters.THIS_ENTITY" in out && "EffectUtils.getPotionDurationString" in out, out)
        assertTrue("CompressedStreamTools.write(" in out && "func_234606_i_()" in out && ").orElse(null)" in out, out)
        assertTrue("getWorldSeed(" in out && "isSolid()" in out && "notifyNeighborsOfStateChange(" in out, out)
        assertTrue("worldProvider(" in out && "adaptEntityPredicate(" in out, out)
    }

    @Test
    fun `batch 31K fixes chunk getHeight vs world, Guava predicates across files, ShapedOreRecipe, FluidStack tag, LootTable, CraftingScreen, and particle sprites`() {
        val tempDir = temp.resolve("batch-31k")
        val src = tempDir.resolve("src/main/java/com/example/b31k")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("GenConsumer.java"),
            """
            package com.example.b31k;
            import com.google.common.base.Predicate;
            import net.minecraft.block.state.IBlockState;
            public class GenConsumer {
                public GenConsumer(IBlockState state, int count, Predicate<IBlockState> pred) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("DistHelper.java"),
            """
            package com.example.b31k;
            public class DistHelper {
                public double getDistance(double x, double y, double z) { return x + y + z; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("B31KAll.java"),
            """
            package com.example.b31k;

            import net.minecraft.block.state.IBlockState;
            import net.minecraft.block.state.pattern.BlockMatcher;
            import net.minecraft.block.state.pattern.BlockStateMatcher;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.audio.ISound;
            import net.minecraft.client.audio.PositionedSoundRecord;
            import net.minecraft.client.audio.Sound;
            import net.minecraft.client.audio.SoundHandler;
            import net.minecraft.client.audio.SoundEventAccessor;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.renderer.entity.RenderPlayer;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.init.Blocks;
            import net.minecraft.init.Items;
            import net.minecraft.init.SoundEvents;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.EnumParticleTypes;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.SoundCategory;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.storage.loot.LootContext;
            import net.minecraft.world.storage.loot.LootPool;
            import net.minecraft.world.storage.loot.LootTable;
            import net.minecraftforge.event.ForgeEventFactory;
            import net.minecraftforge.event.entity.player.ItemTooltipEvent;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.FluidTank;
            import net.minecraftforge.fml.common.Loader;
            import net.minecraftforge.oredict.ShapedOreRecipe;
            import java.util.List;
            import java.util.Random;

            public class B31KAll {
                public static final GenConsumer GEN = new GenConsumer(Blocks.STONE.getDefaultState(), 5, BlockMatcher.forBlock(Blocks.STONE));
                public static class CustomLoot extends LootTable {
                    public CustomLoot() { super(new LootPool[0]); }
                    @Override public List<ItemStack> generateLootForPools(Random r, LootContext c) { return null; }
                }
                public void testAll(World w, Chunk ch, BlockPos pos, FluidStack fs, ItemStack st, BlockStateMatcher bsm, IBlockState state, EntityLiving mob, EntityPlayer player, RenderPlayer rp, DistHelper dh, ItemTooltipEvent tte, Particle pt, TextureAtlasSprite tas) {
                    BlockPos wp = w.getHeight(Heightmap.Type.WORLD_SURFACE, pos);
                    int chY = ch.getHeight(Heightmap.Type.WORLD_SURFACE, pos);
                    ShapedOreRecipe rec = new ShapedOreRecipe(null, new ItemStack(Items.APPLE), "A", 'A', new ItemStack(Items.WHEAT));
                    if (fs.tag != null) {}
                    boolean hasT = st.hasTagCompound();
                    boolean match = bsm.apply(state);
                    Minecraft.getInstance().setIngameFocus();
                    ForgeEventFactory.canEntitySpawn(mob, w, 0, 0, 0, null);
                    ISound snd = PositionedSoundRecord.getMusicRecord(SoundEvents.MUSIC_NETHER);
                    double dist = dh.getDistance(1.0D, 2.0D, 3.0D);
                    List<String> tips = tte.getToolTip();
                    Loader.instance().setActiveModContainer(null);
                    pt.setParticleTexture(tas);
                    Object p = EnumParticleTypes.ITEM_CRACK;
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val out = Files.readString(src.resolve("B31KAll.java"))
        assertTrue("toGuavaPredicate(net.minecraft.block.pattern.BlockMatcher.forBlock(Blocks.STONE))" in out, out)
        assertTrue("super(net.minecraft.loot.LootParameterSets.GENERIC, new LootPool[0], new net.minecraft.loot.functions.ILootFunction[0])" in out, out)
        assertTrue("@Override" !in out.substringAfter("class CustomLoot"), out)
        assertTrue("w.getHeight(Heightmap.Type.WORLD_SURFACE, pos)" in out, out)
        assertTrue("ModporterLegacyWorldCompat.getChunkHeight(ch," in out, out)
        assertTrue("new ModporterLegacyWorldCompat.ShapedOreRecipe(((net.minecraft.util.ResourceLocation) null)," in out, out)
        assertTrue("fs.getTag() != null" in out && "st.hasTag()" in out && "bsm.test(state)" in out, out)
        assertTrue("setGameFocused(true)" in out && "SpawnReason.NATURAL" in out, out)
        assertTrue("SimpleSound.music(" in out && "dh.getDistance(1.0D, 2.0D, 3.0D)" in out, out)
        assertTrue("asStringTooltipList(" in out && "setParticleSprite(pt, tas)" in out && "ParticleTypes.ITEM" in out, out)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("net.minecraft.loot.LootTable <init>" in atCfg, atCfg)
    }

    @Test
    fun `batch 31L rewrites sound constants, block ctors, AxeItem, BedTileEntity, INameable getName, capability orElse, SimpleChannel, WorldProvider, AT entries without reflection`() {
        val tempDir = temp.resolve("batch-31l")
        val src = tempDir.resolve("src/main/java/com/example/b31l")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("CustomHopperTe.java"),
            """
            package com.example.b31l;
            import net.minecraft.tileentity.TileEntityHopper;
            public class CustomHopperTe extends TileEntityHopper {
                public String getName() { return "custom.hopper"; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomBedTe.java"),
            """
            package com.example.b31l;
            import net.minecraft.tileentity.TileEntityBed;
            public class CustomBedTe extends TileEntityBed {
                public CustomBedTe() {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomAirBlock.java"),
            """
            package com.example.b31l;
            import net.minecraft.block.BlockAir;
            public class CustomAirBlock extends BlockAir {
                public CustomAirBlock() { this.lightValue = 6; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomAxe.java"),
            """
            package com.example.b31l;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemAxe;
            public class CustomAxe extends ItemAxe {
                public CustomAxe(Item.ToolMaterial mat) { super(mat, 8.0F, -3.1F); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("B31LAll.java"),
            """
            package com.example.b31l;
            import net.minecraft.client.renderer.WorldVertexBufferUploader;
            import net.minecraft.init.SoundEvents;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.tileentity.ITickable;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraft.world.WorldProvider;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.event.entity.player.PlayerPickupXpEvent;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
            import net.minecraftforge.fml.relauncher.Side;
            public class B31LAll {
                private final WorldVertexBufferUploader uploader = new WorldVertexBufferUploader();
                public static class CustomProvider extends WorldProvider {
                    public void setup() { this.hasSkyLight = true; }
                }
                public Object getCap(World w, Capability<?> cap) { return w.getCapability(cap, null); }
                public static void registerPacket(SimpleNetworkWrapper ch, IMessageHandler<IMessage, IMessage> h, Class<? extends IMessage> cls, int id, Side side) {
                    ch.registerMessage(h, cls, id, side);
                }
                public void useAll(World w, Chunk c, BlockPos pos, ITickable tick, MinecraftServer srv, PlayerPickupXpEvent xp) {
                    Object s = SoundEvents.ENTITY_SMALL_SLIME_SQUISH;
                    Object s2 = SoundEvents.ENTITY_BOBBER_SPLASH;
                    Object s3 = SoundEvents.BLOCK_WOOD_BUTTON_CLICK_ON;
                    tick.update();
                    srv.callFromMainThread(() -> {});
                    c.setBiomeArray(new byte[256]);
                    BlockPos top = w.getHeight(pos);
                    w.getSpawnPoint();
                    w.getWorldInfo().getGameType();
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())

        val hopperOut = Files.readString(src.resolve("CustomHopperTe.java"))
        assertTrue("net.minecraft.util.text.ITextComponent getName()" in hopperOut && "StringTextComponent" in hopperOut, hopperOut)
        val bedOut = Files.readString(src.resolve("CustomBedTe.java"))
        assertTrue("super();" in bedOut, bedOut)
        val airOut = Files.readString(src.resolve("CustomAirBlock.java"))
        assertTrue("AbstractBlock.Properties.create(" in airOut && "setLightLevel((state) -> 6)" in airOut, airOut)
        val axeOut = Files.readString(src.resolve("CustomAxe.java"))
        assertTrue("new net.minecraft.item.Item.Properties()" in axeOut, axeOut)
        val allOut = Files.readString(src.resolve("B31LAll.java"))
        assertTrue("java.lang.reflect." !in allOut, allOut)
        assertTrue("ENTITY_SLIME_SQUISH_SMALL" in allOut && "ENTITY_FISHING_BOBBER_SPLASH" in allOut && "BLOCK_WOODEN_BUTTON_CLICK_ON" in allOut, allOut)
        assertTrue("tick.tick();" in allOut && "srv.execute(" in allOut && "w.getHeight(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE, pos)" in allOut, allOut)
        assertTrue(".orElse(null)" in allOut && "PlayerXpEvent.PickupXp" in allOut && "registerLegacyMessage(" in allOut, allOut)
    }

    @Test
    fun `batch 31M handles tickable subinterface update, getMapData rename, FieldWrapper, ModelRenderer TexturedQuad ATs without reflection`() {
        val tempDir = temp.resolve("batch-31m")
        val src = tempDir.resolve("src/main/java/com/example/b31m")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("IDataMgr.java"),
            """
            package com.example.b31m;
            import net.minecraft.util.ITickable;
            public interface IDataMgr extends ITickable {
                boolean isDirty();
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomMapItem.java"),
            """
            package com.example.b31m;
            import net.minecraft.item.ItemMap;
            import net.minecraft.item.ItemStack;
            import net.minecraft.world.World;
            import net.minecraft.world.storage.MapData;
            public class CustomMapItem extends ItemMap {
                public static class SubMapData extends MapData { public SubMapData(String s) { super(s); } }
                public SubMapData getMapData(ItemStack st, World w) { return null; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("B31MAll.java"),
            """
            package com.example.b31m;
            import net.minecraft.client.model.ModelBox;
            import net.minecraft.client.model.TexturedQuad;
            import net.minecraft.entity.effect.EntityLightningBolt;
            import net.minecraft.world.World;
            import net.minecraftforge.common.config.FieldWrapper;
            public class B31MAll {
                public static class CustomBolt extends EntityLightningBolt {
                    public CustomBolt(World w) { super(w, 0, 0, 0, true); }
                }
                public void useAll(IDataMgr mgr, ModelBox mb, java.lang.reflect.Field f, net.minecraft.world.World w, java.util.List<net.minecraft.client.renderer.entity.layers.LayerRenderer<net.minecraft.entity.player.PlayerEntity, ?>> layerRenderers, net.minecraft.entity.Entity target, net.minecraft.util.math.AxisAlignedBB box) {
                    if (mgr != null) mgr.update();
                    TexturedQuad[] q = mb.quadList;
                    boolean ok = FieldWrapper.hasWrapperFor(f);
                    java.util.Iterator<net.minecraft.client.renderer.entity.layers.LayerRenderer<net.minecraft.entity.player.PlayerEntity, ?>> it = layerRenderers.iterator();
                    java.util.List<net.minecraft.entity.EntityCreature> list = w.getEntitiesWithinAABB(target.getClass(), box);
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val mapOut = Files.readString(src.resolve("CustomMapItem.java"))
        assertTrue("getCustomMapData(" in mapOut, mapOut)
        val allOut = Files.readString(src.resolve("B31MAll.java"))
        assertTrue("mgr.tick()" in allOut && "toLegacyQuads(" in allOut && "FieldWrapper.hasWrapperFor(f)" in allOut, allOut)
        assertTrue("this.setPosition(0, 0, 0)" in allOut, allOut)
        assertTrue("Iterator<? extends " in allOut && "LayerRenderer" in allOut && "List<? extends " in allOut && "MobEntity>" in allOut, allOut)
        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("ModelRenderer\$TexturedQuad" in atCfg && "ModelRenderer\$PositionTextureVertex" in atCfg, atCfg)
    }

    @Test
    fun `batch 31M2 handles IRenderHandler peer sky interface, LayerRenderer prepended ctor callsite, inherited canGrowUp, MutableBlockPos loop, SimpleSound 10-arg, fireBlockHarvesting expr, and non-TargetGoal bool isSuitableTarget`() {
        val tempDir = temp.resolve("batch-31m2")
        val src = tempDir.resolve("src/main/java/com/example/b31m2")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("ICustomSky.java"),
            """
            package com.example.b31m2;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.multiplayer.WorldClient;
            public interface ICustomSky {
                void render(float partialTicks, WorldClient world, Minecraft mc);
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomSkyHandler.java"),
            """
            package com.example.b31m2;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.multiplayer.WorldClient;
            import net.minecraftforge.client.IRenderHandler;
            public class CustomSkyHandler extends IRenderHandler implements ICustomSky {
                @Override
                public void render(float partialTicks, WorldClient world, Minecraft mc) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomLayer.java"),
            """
            package com.example.b31m2;
            import net.minecraft.client.entity.AbstractClientPlayer;
            import net.minecraft.client.renderer.entity.layers.LayerRenderer;
            public class CustomLayer implements LayerRenderer<AbstractClientPlayer> {
                public CustomLayer(boolean flag) {}
                @Override public void doRenderLayer(AbstractClientPlayer p, float f0, float f1, float f2, float f3, float f4, float f5, float f6) {}
                @Override public boolean shouldCombineTextures() { return false; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomRenderer.java"),
            """
            package com.example.b31m2;
            import net.minecraft.client.entity.AbstractClientPlayer;
            import net.minecraft.client.model.ModelBiped;
            import net.minecraft.client.renderer.entity.RenderLivingBase;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.util.ResourceLocation;
            public class CustomRenderer extends RenderLivingBase<AbstractClientPlayer> {
                public CustomRenderer(RenderManager m) {
                    super(m, new ModelBiped(), 0.5F);
                    CustomLayer layer = new CustomLayer(true);
                }
                @Override protected ResourceLocation getEntityTexture(AbstractClientPlayer e) { return null; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("BaseCropBlock.java"),
            """
            package com.example.b31m2;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public class BaseCropBlock extends Block {
                public BaseCropBlock() { super(Material.PLANTS); }
                protected boolean canGrowUp(World w, BlockPos p, IBlockState s, int h) { return true; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ChildCropBlock.java"),
            """
            package com.example.b31m2;
            import java.util.Iterator;
            import java.util.Random;
            import net.minecraft.block.IGrowable;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.BlockPos.MutableBlockPos;
            import net.minecraft.world.IBlockAccess;
            import net.minecraft.world.World;
            public class ChildCropBlock extends BaseCropBlock implements IGrowable {
                @Override
                public boolean canGrow(IBlockAccess worldIn, BlockPos pos, IBlockState state, boolean isClient) {
                    return this.canGrowUp(worldIn, pos, state, 1);
                }
                @Override public boolean canUseBonemeal(World w, Random r, BlockPos p, IBlockState s) { return true; }
                @Override public void grow(World w, Random r, BlockPos p, IBlockState s) {
                    Iterable<BlockPos> itb = BlockPos.getAllInBoxMutable(p, p);
                    for (MutableBlockPos mp : itb) { this.readPos(mp); }
                    Iterator<BlockPos> it = itb.iterator();
                    MutableBlockPos nextPos = it.next();
                }
                private int readPos(MutableBlockPos mp) { return mp.getX(); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("BaseCustomGoal.java"),
            """
            package com.example.b31m2;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.ai.EntityAIBase;
            public abstract class BaseCustomGoal extends EntityAIBase {
                protected boolean isSuitableTarget(EntityLivingBase target, boolean includeInvincibles) { return true; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SubCustomGoal.java"),
            """
            package com.example.b31m2;
            import net.minecraft.entity.EntityLivingBase;
            public class SubCustomGoal extends BaseCustomGoal {
                public boolean check(EntityLivingBase target) { return this.isSuitableTarget(target, false); }
                @Override public boolean shouldExecute() { return false; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SdkSuperOverrideGoal.java"),
            """
            package com.example.b31m2;
            import net.minecraft.entity.EntityCreature;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.ai.EntityAIHurtByTarget;
            public class SdkSuperOverrideGoal extends EntityAIHurtByTarget {
                public SdkSuperOverrideGoal(EntityCreature e) { super(e, false); }
                @Override
                protected boolean isSuitableTarget(EntityLivingBase target, boolean ignoreDisabledDamage) {
                    return super.isSuitableTarget(target, false);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MiscCallsites.java"),
            """
            package com.example.b31m2;
            import java.io.IOException;
            import net.minecraft.client.audio.ISound;
            import net.minecraft.client.audio.PositionedSoundRecord;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.item.ItemStack;
            import net.minecraft.network.PacketBuffer;
            import net.minecraft.util.NonNullList;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.SoundCategory;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraftforge.event.ForgeEventFactory;
            public class MiscCallsites {
                public void run(World w, BlockPos p, EntityPlayer player, ResourceLocation rl, PacketBuffer buf) {
                    float chance = ForgeEventFactory.fireBlockHarvesting(NonNullList.<ItemStack>create(), w, p, w.getBlockState(p), 0, 1.0F, false, player);
                    ISound snd = new PositionedSoundRecord(rl, SoundCategory.AMBIENT, 1, 1, false, 0, ISound.AttenuationType.NONE, 0, 0, 0) {};
                    try {
                        buf.readCompoundTag();
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomBookGui.java"),
            """
            package com.example.b31m2;
            import java.io.IOException;
            import net.minecraft.client.gui.GuiScreen;
            public class CustomBookGui extends GuiScreen {
                @Override
                public void handleMouseInput() throws IOException {
                    try {
                        super.handleMouseInput();
                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val skyOut = Files.readString(src.resolve("ICustomSky.java"))
        assertTrue("default void render(" in skyOut, skyOut)
        val rendOut = Files.readString(src.resolve("CustomRenderer.java"))
        assertTrue("new CustomLayer(this, true)" in rendOut, rendOut)
        val cropOut = Files.readString(src.resolve("ChildCropBlock.java"))
        assertTrue("World) worldIn" in cropOut && "for (net.minecraft.util.math.BlockPos mp : itb)" in cropOut && "net.minecraft.util.math.BlockPos nextPos = it.next()" in cropOut && "readPos(net.minecraft.util.math.BlockPos mp)" in cropOut, cropOut)
        val goalOut = Files.readString(src.resolve("SubCustomGoal.java"))
        assertTrue("this.isSuitableTarget(target, false)" in goalOut && "EntityPredicate.DEFAULT" !in goalOut, goalOut)
        val sdkGoalOut = Files.readString(src.resolve("SdkSuperOverrideGoal.java"))
        assertTrue("super.isSuitableTarget(target, net.minecraft.entity.EntityPredicate.DEFAULT)" in sdkGoalOut, sdkGoalOut)
        val miscOut = Files.readString(src.resolve("MiscCallsites.java"))
        assertTrue("float chance = 1.0F;" in miscOut && "AttenuationType.NONE, 0, 0, 0, false)" in miscOut && "catch (IOException" !in miscOut && "buf.readCompoundTag()" in miscOut, miscOut)
        val guiOut = Files.readString(src.resolve("CustomBookGui.java"))
        assertTrue("catch (IOException" !in guiOut, guiOut)
    }

    @Test
    fun `batch 31N handles singleton EnumProperty safe state container with get and static ClassExpr pure ModBus registration`() {
        val tempDir = temp.resolve("batch-31n")
        val src = tempDir.resolve("src/main/java/com/example/b31n")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("SingleTypeBlock.java"),
            """
            package com.example.b31n;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.properties.IProperty;
            import net.minecraft.block.properties.PropertyEnum;
            import net.minecraft.block.state.BlockStateContainer;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.IStringSerializable;
            public class SingleTypeBlock extends Block {
                public static final PropertyEnum<SingleType> VARIANT = PropertyEnum.create("variant", SingleType.class);
                public SingleTypeBlock() {
                    super(Material.ROCK);
                    this.setDefaultState(this.blockState.getBaseState().withProperty(VARIANT, SingleType.ONLY_VALUE));
                }
                @Override
                protected BlockStateContainer createBlockState() {
                    return new BlockStateContainer(this, new IProperty[] { VARIANT });
                }
                @Override
                public IBlockState getStateFromMeta(int meta) {
                    return this.getDefaultState().withProperty(VARIANT, SingleType.ONLY_VALUE);
                }
                @Override
                public int getMetaFromState(IBlockState state) {
                    return state.getValue(VARIANT).ordinal();
                }
                public enum SingleType implements IStringSerializable {
                    ONLY_VALUE;
                    @Override public String getName() { return "only_value"; }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("StaticBlockReg.java"),
            """
            package com.example.b31n;
            import net.minecraft.block.Block;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            public class StaticBlockReg {
                @SubscribeEvent
                public static void onBlocks(RegistryEvent.Register<Block> e) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MissingMapHandler.java"),
            """
            package com.example.b31n;
            import net.minecraft.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            public class MissingMapHandler {
                @SubscribeEvent
                public static void onMissing(RegistryEvent.MissingMappings<Item> e) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ExampleMod.java"),
            """
            package com.example.b31n;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            @Mod(modid = "b31n", name = "B31N", version = "1.0")
            public class ExampleMod {
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    MinecraftForge.EVENT_BUS.register(StaticBlockReg.class);
                    MinecraftForge.EVENT_BUS.register(MissingMapHandler.class);
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val blockOut = Files.readString(src.resolve("SingleTypeBlock.java"))
        assertTrue("addValidProperties(builder, VARIANT)" in blockOut, blockOut)
        assertTrue("withPropertySafe(" in blockOut && "getPropertySafe(state, VARIANT)" in blockOut, blockOut)
        val modOut = Files.readString(src.resolve("ExampleMod.java"))
        assertTrue("getModEventBus().register(StaticBlockReg.class)" in modOut, modOut)
        assertTrue("MinecraftForge.EVENT_BUS.register(MissingMapHandler.class)" in modOut, modOut)
        val compatOut = Files.readString(tempDir.resolve("src/main/java/com/example/b31n/ModporterLegacyWorldCompat.java"))
        assertTrue("public static void addValidProperties(" in compatOut && "public static <T extends Comparable<T>> T getPropertySafe(" in compatOut, compatOut)
    }

    @Test
    fun `batch 31O scopes EnumHelper extensible enum injection to exact FQN and matching constructors`() {
        val tempDir = temp.resolve("batch-31o")
        val src = tempDir.resolve("src/main/java/com/example/b31o")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("UnrelatedLeavesBlock.java"),
            """
            package com.example.b31o;
            public class UnrelatedLeavesBlock {
                public static enum Type {
                    A, B
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomKind.java"),
            """
            package com.example.b31o;
            public enum CustomKind {
                BASE(1);
                public final int id;
                CustomKind(int id) { this.id = id; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("EnumHelperCaller.java"),
            """
            package com.example.b31o;
            import net.minecraft.block.BlockChest;
            import net.minecraftforge.common.util.EnumHelper;
            public class EnumHelperCaller {
                public static final BlockChest.Type CUSTOM_CHEST = EnumHelper.addEnum(BlockChest.Type.class, "CUSTOM_CHEST", new Class[0], new Object[0]);
                public static final CustomKind EXTRA = EnumHelper.addEnum(CustomKind.class, "EXTRA", new Class[] { int.class }, 5);
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val leavesOut = Files.readString(src.resolve("UnrelatedLeavesBlock.java"))
        assertTrue("IExtensibleEnum" !in leavesOut && "create(" !in leavesOut, leavesOut)
        val kindOut = Files.readString(src.resolve("CustomKind.java"))
        assertTrue("IExtensibleEnum" in kindOut && "public static CustomKind create(String modporterEnumName, int modporterArg0)" in kindOut, kindOut)
        val callerOut = Files.readString(src.resolve("EnumHelperCaller.java"))
        assertTrue("CustomKind.create(\"EXTRA\", 5)" in callerOut, callerOut)
    }

    @Test
    fun `batch 31P routes external item addPropertyOverride through dist-safe ModporterLegacyDistCompat without ClientWorld leakage`() {
        val tempDir = temp.resolve("batch-31p")
        val src = tempDir.resolve("src/main/java/com/example/b31p")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            src.resolve("PropHelper.java"),
            """
            package com.example.b31p;
            import net.minecraft.item.Item;
            import net.minecraft.util.ResourceLocation;
            public class PropHelper {
                public static void addHelperProp(Item item) {
                    item.addPropertyOverride(new ResourceLocation("stage"), (stack, world, entity) -> 0.0F);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("IPropCap.java"),
            """
            package com.example.b31p;
            import net.minecraft.item.Item;
            import net.minecraft.util.ResourceLocation;
            public interface IPropCap {
                static void addIfaceProp(Item item) {
                    item.addPropertyOverride(new ResourceLocation("equipped"), (stack, world, entity) -> 1.0F);
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())
        val helperOut = Files.readString(src.resolve("PropHelper.java"))
        assertTrue("ModporterLegacyDistCompat.registerItemPropertyOverride(" in helperOut, helperOut)
        assertTrue("ItemModelsProperties" !in helperOut && "ClientWorld" !in helperOut, helperOut)
        val ifaceOut = Files.readString(src.resolve("IPropCap.java"))
        assertTrue("ModporterLegacyDistCompat.registerItemPropertyOverride(" in ifaceOut, ifaceOut)
        assertTrue("ItemModelsProperties" !in ifaceOut && "ClientWorld" !in ifaceOut, ifaceOut)
        val distPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyDistCompat.java" }.findFirst().orElseThrow()
        }
        val distOut = Files.readString(distPath)
        assertTrue("LegacyItemPropertyGetter" in distOut && "registerItemPropertyOverride(" in distOut && "ClientAccess.registerItemProperty(" in distOut, distOut)
    }

    @Test
    fun `batch 31Q scopes GL thread guards preserves chained setRegistryName and drops duplicate static preInit listener`() {
        val tempDir = temp.resolve("batch-31q")
        val src = tempDir.resolve("src/main/java/com/example/samplemod/common")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "samplemod", "name": "SampleMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.samplemod.common;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.entity.Entity;
            import net.minecraft.item.Item;
            import net.minecraft.world.World;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.Mod.EventHandler;
            import net.minecraftforge.fml.common.event.FMLInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.registry.EntityRegistry;
            @Mod(modid = "samplemod", name = "SampleMod", version = "1.0.0")
            public class SampleMod {
                @Mod.Instance("samplemod")
                public static SampleMod instance;
                @EventHandler
                public static void preInit(FMLPreInitializationEvent event) {
                    registerEntity(SampleEntity.class, "sample_entity");
                }
                private static void registerEntity(Class<? extends Entity> cls, String name) {
                    EntityRegistry.registerModEntity(new net.minecraft.util.ResourceLocation("samplemod", name), cls, name, 0, instance, 64, 3, true);
                }
                @EventHandler
                public void init(FMLInitializationEvent event) {}
                @EventHandler
                public void postInit(FMLPostInitializationEvent event) {}
                public static class SampleEntity extends Entity {
                    public SampleEntity(World w) { super(w); }
                    protected void entityInit() {}
                    protected void readEntityFromNBT(net.minecraft.nbt.NBTTagCompound nbt) {}
                    protected void writeEntityToNBT(net.minecraft.nbt.NBTTagCompound nbt) {}
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleEffect.java"),
            """
            package com.example.samplemod.common;
            import net.minecraft.potion.Potion;
            import net.minecraft.potion.PotionEffect;
            import net.minecraftforge.fml.relauncher.Side;
            import net.minecraftforge.fml.relauncher.SideOnly;
            import org.lwjgl.opengl.GL11;
            public class SampleEffect {
                private SamplePotion potion;
                public void registerPotion(String name) {
                    this.potion = (SamplePotion) new SamplePotion(false, 0).setRegistryName("samplemod", name);
                }
                public static class SamplePotion extends Potion {
                    public SamplePotion(boolean bad, int color) { super(bad, color); }
                    @SideOnly(Side.CLIENT)
                    public void renderInventoryEffect(int x, int y, PotionEffect effect, net.minecraft.client.Minecraft mc) {
                        GL11.glBegin(GL11.GL_QUADS);
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleRegistryHelper.java"),
            """
            package com.example.samplemod.common;
            import net.minecraft.block.Block;
            import net.minecraft.item.Item;
            public class SampleRegistryHelper {
                public static void registerBlock(Block block, String name) {
                    block.setRegistryName("samplemod", name).setTranslationKey("samplemod." + name);
                }
                public static void registerItem(Item item, String name) {
                    item.setRegistryName("samplemod", name).setTranslationKey("samplemod." + name);
                    item.setTranslationKey("unused");
                }
            }
            """.trimIndent(),
        )
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())

        val effectOut = Files.readString(src.resolve("SampleEffect.java"))
        assertFalse("RenderSystem.isOnRenderThread()" in effectOut, effectOut)
        assertFalse("recordRenderCall(" in effectOut, effectOut)

        val regOut = Files.readString(src.resolve("SampleRegistryHelper.java"))
        assertTrue("block.setRegistryName(" in regOut && "item.setRegistryName(" in regOut, regOut)
        assertTrue("ModporterLegacyResourceLocations.of(\"samplemod\", name)" in regOut, regOut)
        assertFalse("setTranslationKey" in regOut, regOut)

        val modOut = Files.readString(src.resolve("SampleMod.java"))
        assertFalse("-> SampleMod.preInit(" in modOut, modOut)
        assertFalse("this::preInit" in modOut, modOut)
        assertTrue("this::init" in modOut && "this::postInit" in modOut, modOut)
    }

    @Test
    fun `batch 31R guards getEffectiveSide with physical dist makes client packet factories dist-safe deduplicates bidirectional registerLegacyMessage and resolves queued entity renderers`() {
        val tempDir = temp.resolve("batch-31r")
        val commonSrc = tempDir.resolve("src/main/java/com/example/b31r/common")
        val clientSrc = tempDir.resolve("src/main/java/com/example/b31r/client")
        Files.createDirectories(commonSrc)
        Files.createDirectories(clientSrc)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31r", "name": "B31RMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            commonSrc.resolve("SampleSickness.java"),
            """
            package com.example.b31r.common;
            import net.minecraftforge.fml.common.FMLCommonHandler;
            import net.minecraftforge.fml.relauncher.Side;
            import net.minecraftforge.fml.relauncher.SideOnly;
            public enum SampleSickness {
                FINE;
                SampleSickness() {
                    if (FMLCommonHandler.instance().getEffectiveSide() == Side.CLIENT) {
                        updateLines();
                    }
                }
                @SideOnly(Side.CLIENT)
                public void updateLines() {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            commonSrc.resolve("BaseMsg.java"),
            """
            package com.example.b31r.common;
            import io.netty.buffer.ByteBuf;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            public class BaseMsg implements IMessage {
                public void fromBytes(ByteBuf buf) {}
                public void toBytes(ByteBuf buf) {}
                public void process(MessageContext ctx) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            commonSrc.resolve("SampleNetRegistry.java"),
            """
            package com.example.b31r.common;
            import net.minecraft.client.Minecraft;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
            import net.minecraftforge.fml.relauncher.Side;
            public class SampleNetRegistry {
                private static final SimpleNetworkWrapper CHANNEL = new SimpleNetworkWrapper("b31r");
                private static int nextId = 0;
                public static void init() {
                    registerMessage(BaseMsg.class, Side.CLIENT);
                    registerMessage(BaseMsg.class, Side.SERVER);
                }
                private static void registerMessage(Class<? extends BaseMsg> cls, Side toSide) {
                    CHANNEL.registerMessage(getHandler(toSide), cls, nextId++, toSide);
                }
                private static IMessageHandler<BaseMsg, IMessage> getHandler(Side toSide) {
                    if (toSide == Side.CLIENT) return new ClientHandler();
                    return new ServerHandler();
                }
                private static class ClientHandler implements IMessageHandler<BaseMsg, IMessage> {
                    public IMessage onMessage(BaseMsg m, MessageContext ctx) {
                        Minecraft.getMinecraft();
                        return null;
                    }
                }
                private static class ServerHandler implements IMessageHandler<BaseMsg, IMessage> {
                    public IMessage onMessage(BaseMsg m, MessageContext ctx) {
                        return null;
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            clientSrc.resolve("SampleClientLookup.java"),
            """
            package com.example.b31r.client;
            import net.minecraft.client.Minecraft;
            import net.minecraft.entity.Entity;
            public class SampleClientLookup {
                public static Object findRenderer(Class<? extends Entity> cls) {
                    return Minecraft.getMinecraft().getRenderManager().getEntityClassRenderObject(cls);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())

        val sickOut = Files.readString(commonSrc.resolve("SampleSickness.java"))
        assertTrue(
            "FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT && net.minecraftforge.fml.common.thread.EffectiveSide.get().isClient()" in sickOut,
            sickOut,
        )

        val netOut = Files.readString(commonSrc.resolve("SampleNetRegistry.java"))
        assertTrue(
            "(toSide) == net.minecraftforge.api.distmarker.Dist.CLIENT ? net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_CLIENT : net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_SERVER" in netOut,
            netOut,
        )
        assertTrue("FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT" in netOut, netOut)
        assertTrue("ClientHandler.handle(" in netOut && "ClientHandler::handle" !in netOut, netOut)
        assertTrue("ServerHandler::handle" in netOut, netOut)

        val netBridgePath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyNetworkBridge.java" }.findFirst().orElseThrow()
        }
        val netBridgeOut = Files.readString(netBridgePath)
        assertTrue("LEGACY_MESSAGE_HANDLERS" in netBridgeOut, netBridgeOut)

        val modelsPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyModels.java" }.findFirst().orElseThrow()
        }
        val modelsOut = Files.readString(modelsPath)
        assertTrue("CACHED_ENTITY_RENDERERS" in modelsOut && "modporter.1165.entityRenderersByClass" in modelsOut, modelsOut)
    }

    @Test
    fun `batch 31S de-reflects ReflectionHelper findMethod and findField into AT-backed direct accesses and prunes reflection catches`() {
        val tempDir = temp.resolve("batch-31s")
        val src = tempDir.resolve("src/main/java/com/example/b31s")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31s", "name": "B31SMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleAMob.java"),
            """
            package example.mod;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.util.SoundEvent;
            public class SampleAMob extends EntityLiving {
                @Override
                protected SoundEvent getAmbientSound() {
                    return null;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleSoundTile.java"),
            """
            package com.example.b31s;
            import java.lang.reflect.InvocationTargetException;
            import java.lang.reflect.Method;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.util.SoundEvent;
            import net.minecraftforge.fml.relauncher.ReflectionHelper;
            public class SampleSoundTile {
                private static final Method m_sound;
                static {
                    m_sound = ReflectionHelper.findMethod(EntityLiving.class, "getAmbientSound", "func_184639_G");
                    m_sound.setAccessible(true);
                }
                public SoundEvent readSound(Entity entity) {
                    try {
                        return (SoundEvent) m_sound.invoke(entity);
                    } catch (IllegalAccessException | IllegalArgumentException | InvocationTargetException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleLootHelper.java"),
            """
            package com.example.b31s;
            import java.lang.reflect.Field;
            import java.util.List;
            import net.minecraft.world.storage.loot.LootPool;
            import net.minecraft.world.storage.loot.LootTable;
            import net.minecraft.world.storage.loot.conditions.LootCondition;
            import net.minecraftforge.fml.relauncher.ReflectionHelper;
            public class SampleLootHelper {
                private static final Field f_pools = ReflectionHelper.findField(LootTable.class, "pools", "field_186466_c", "c");
                @SuppressWarnings("unchecked")
                public List<LootPool> readPools(LootTable table) {
                    try {
                        return (List<LootPool>) f_pools.get(table);
                    } catch (IllegalAccessException e) {
                        throw new RuntimeException(e);
                    }
                }
                @SuppressWarnings("unchecked")
                public List<LootCondition> readConditions(LootPool pool) {
                    Field f2 = ReflectionHelper.findField(LootPool.class, "poolConditions", "field_186454_b", "b");
                    try {
                        return (List<LootCondition>) f2.get(pool);
                    } catch (IllegalAccessException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleRodHelper.java"),
            """
            package com.example.b31s;
            import java.lang.reflect.Field;
            import net.minecraft.client.renderer.ItemRenderer;
            import net.minecraftforge.fml.relauncher.ReflectionHelper;
            public class SampleRodHelper {
                private static Field f_prog;
                public void reset(ItemRenderer renderer) {
                    try {
                        if (f_prog == null) {
                            f_prog = ReflectionHelper.findField(ItemRenderer.class, "equippedProgressMainHand", "field_187469_f", "f");
                        }
                        f_prog.set(renderer, 1.0f);
                    } catch (IllegalArgumentException | IllegalAccessException e) {
                        e.printStackTrace();
                    }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        assertTrue(Forge1122To1165TypedApiPass(null).apply(tempDir).errors.isEmpty())

        val soundOut = Files.readString(src.resolve("SampleSoundTile.java"))
        assertFalse("m_sound" in soundOut || "findMethod" in soundOut || "setAccessible" in soundOut, soundOut)
        assertTrue("((net.minecraft.entity.MobEntity) (entity)).getAmbientSound()" in soundOut, soundOut)
        assertTrue("catch (IllegalArgumentException e)" in soundOut, soundOut)

        val lootOut = Files.readString(src.resolve("SampleLootHelper.java"))
        assertFalse("f_pools" in lootOut || "f2" in lootOut || "findField" in lootOut || "IllegalAccessException" in lootOut, lootOut)
        assertTrue("((net.minecraft.loot.LootTable) (table)).pools" in lootOut, lootOut)
        assertTrue("((net.minecraft.loot.LootPool) (pool)).conditions" in lootOut, lootOut)

        val rodOut = Files.readString(src.resolve("SampleRodHelper.java"))
        assertFalse("f_prog" in rodOut || "findField" in rodOut || "IllegalAccessException" in rodOut, rodOut)
        assertTrue("((net.minecraft.client.renderer.FirstPersonRenderer) (renderer)).equippedProgressMainHand = (1.0f);" in rodOut, rodOut)

        val atOut = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        assertTrue("public net.minecraft.entity.MobEntity func_184639_G" in atOut, atOut)
        assertTrue("public-f net.minecraft.loot.LootTable field_186466_c" in atOut, atOut)
        assertTrue("public-f net.minecraft.loot.LootPool field_186454_b" in atOut, atOut)
        assertTrue("public-f net.minecraft.client.renderer.FirstPersonRenderer field_187469_f" in atOut, atOut)

        val mobOut = Files.readString(src.resolve("SampleAMob.java"))
        assertTrue("public SoundEvent getAmbientSound()" in mobOut, mobOut)
    }

    @Test
    fun `batch 31T rewrites legacy Block attach predicates to tag-free compat and marks dynamic getShape blocks variableOpacity`() {
        val tempDir = temp.resolve("batch-31t")
        val src = tempDir.resolve("src/main/java/com/example/b31t")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31t", "name": "B31TMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleWallBlock.java"),
            """
            package com.example.b31t;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IBlockAccess;
            public class SampleWallBlock extends Block {
                private static final AxisAlignedBB FALLBACK_AABB = new AxisAlignedBB(0.25D, 0.0D, 0.25D, 0.75D, 1.0D, 0.75D);
                public SampleWallBlock() {
                    super(Material.ROCK);
                }
                @Override
                public AxisAlignedBB getBoundingBox(IBlockState state, IBlockAccess source, BlockPos pos) {
                    IBlockState actual = this.getActualState(state, source, pos);
                    return FALLBACK_AABB;
                }
                protected static boolean isExcep(Block block) {
                    return Block.isExceptBlockForAttachWithPiston(block) || isExceptBlockForAttachWithPiston(block);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleStaticBlock.java"),
            """
            package com.example.b31t;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IBlockAccess;
            public class SampleStaticBlock extends Block {
                private static final AxisAlignedBB STATIC_AABB = new AxisAlignedBB(0.0D, 0.0D, 0.0D, 1.0D, 0.5D, 1.0D);
                public SampleStaticBlock() {
                    super(Material.ROCK);
                }
                @Override
                public AxisAlignedBB getBoundingBox(IBlockState state, IBlockAccess source, BlockPos pos) {
                    return STATIC_AABB;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val wallOut = Files.readString(src.resolve("SampleWallBlock.java"))
        assertTrue("ModporterLegacyWorldCompat.cannotAttach(" in wallOut, wallOut)
        assertFalse("Block.cannotAttach(" in wallOut, wallOut)
        assertTrue("public boolean isVariableOpacity()" in wallOut, wallOut)

        val staticOut = Files.readString(src.resolve("SampleStaticBlock.java"))
        assertTrue("getShape(" in staticOut, staticOut)
        assertFalse("isVariableOpacity" in staticOut, staticOut)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("public static boolean cannotAttach(" in compatOut, compatOut)
    }

    @Test
    fun `batch 31U guards overridden Item setDamage against 1_16_5 ItemStack setTag re-entrancy`() {
        val tempDir = temp.resolve("batch-31u")
        val src = tempDir.resolve("src/main/java/com/example/b31u")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31u", "name": "B31UMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleArmorItem.java"),
            """
            package com.example.b31u;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.item.ItemArmor;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            public class SampleArmorItem extends ItemArmor {
                public SampleArmorItem(EntityEquipmentSlot slot) {
                    super(ArmorMaterial.IRON, 0, slot);
                }
                @Override
                public void setDamage(ItemStack stack, int damage) {
                    if (!stack.hasTagCompound()) {
                        stack.setTagCompound(new NBTTagCompound());
                    }
                    super.setDamage(stack, damage);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleNonItem.java"),
            """
            package com.example.b31u;
            public class SampleNonItem {
                public void setDamage(float amount) {}
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val armorOut = Files.readString(src.resolve("SampleArmorItem.java"))
        assertTrue("ModporterLegacyWorldCompat.enterItemSetDamage(SampleArmorItem.class, stack)" in armorOut, armorOut)
        assertTrue("super.setDamage(stack, damage);" in armorOut, armorOut)
        assertTrue("ModporterLegacyWorldCompat.exitItemSetDamage(SampleArmorItem.class, stack);" in armorOut, armorOut)

        val nonItemOut = Files.readString(src.resolve("SampleNonItem.java"))
        assertFalse("enterItemSetDamage" in nonItemOut, nonItemOut)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("enterItemSetDamage(" in compatOut && "exitItemSetDamage(" in compatOut, compatOut)
    }

    @Test
    fun `batch 31V preserves and registers custom attributes preserves TileEntity super chains and guards ChunkEvent IChunk casts`() {
        val tempDir = temp.resolve("batch-31v")
        val src = tempDir.resolve("src/main/java/com/example/b31v")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31v", "name": "B31VMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleBoolAttr.java"),
            """
            package com.example.b31v;
            import net.minecraft.entity.ai.attributes.IAttribute;
            import net.minecraft.entity.ai.attributes.RangedAttribute;
            public class SampleBoolAttr extends RangedAttribute {
                public SampleBoolAttr(IAttribute parent, String name, boolean defVal) {
                    super(parent, name, defVal ? 1 : 0, 0, 1);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleMob.java"),
            """
            package com.example.b31v;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.ai.attributes.IAttribute;
            import net.minecraft.world.World;
            public class SampleMob extends EntityLiving {
                public static final IAttribute CUSTOM_TRAIL = new SampleBoolAttr(null, "b31v.trail", false);
                protected static final IAttribute CUSTOM_RANGE = new SampleBoolAttr(null, "b31v.range", false);
                public SampleMob(World world) { super(world); }
                @Override
                protected void applyEntityAttributes() {
                    super.applyEntityAttributes();
                    this.getAttributeMap().registerAttribute(CUSTOM_TRAIL).setBaseValue(1);
                    this.getAttributeMap().registerAttribute(CUSTOM_RANGE);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("BaseInvTile.java"),
            """
            package com.example.b31v;
            import net.minecraft.tileentity.TileEntity;
            public class BaseInvTile extends TileEntity {
                protected final String label;
                public BaseInvTile(String label) {
                    this.label = label;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MidPotTile.java"),
            """
            package com.example.b31v;
            public class MidPotTile extends BaseInvTile {
                public MidPotTile() {
                    super("pot");
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SubPotTile.java"),
            """
            package com.example.b31v;
            public class SubPotTile extends MidPotTile {
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleChunkHandler.java"),
            """
            package com.example.b31v;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraftforge.event.world.ChunkDataEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            public class SampleChunkHandler {
                private static void acceptChunk(Chunk chunk) {}
                private static void acceptWorld(World world) {}
                @SubscribeEvent
                public static void onSave(ChunkDataEvent.Save event) {
                    acceptChunk(event.getChunk());
                    acceptWorld(event.getWorld());
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val mobOut = Files.readString(src.resolve("SampleMob.java"))
        assertTrue(".createMutableAttribute(CUSTOM_TRAIL, 1)" in mobOut, mobOut)
        assertTrue(".createMutableAttribute(CUSTOM_RANGE)" in mobOut, mobOut)
        assertTrue("public static final Attribute CUSTOM_RANGE" in mobOut, mobOut)

        val regPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterModBusRegistrations.java" }.findFirst().orElseThrow()
        }
        val regOut = Files.readString(regPath)
        assertTrue("registerAttributes(RegistryEvent.Register<net.minecraft.entity.ai.attributes.Attribute>" in regOut, regOut)
        assertTrue("com.example.b31v.SampleMob.CUSTOM_TRAIL" in regOut, regOut)
        assertTrue("com.example.b31v.SampleMob.CUSTOM_RANGE" in regOut, regOut)

        val midOut = Files.readString(src.resolve("MidPotTile.java"))
        assertTrue("super(\"pot\");" in midOut, midOut)
        val subOut = Files.readString(src.resolve("SubPotTile.java"))
        assertTrue("public SubPotTile()" in subOut && "super();" in subOut && "this(TYPE);" !in subOut, subOut)
        assertTrue("getType()" in subOut && "SubPotTile(net.minecraft.tileentity.TileEntityType<?> tileEntityTypeIn)" in subOut, subOut)

        val handlerOut = Files.readString(src.resolve("SampleChunkHandler.java"))
        assertTrue("event.getChunk() instanceof net.minecraft.world.chunk.Chunk" in handlerOut, handlerOut)
        assertTrue("event.getWorld() instanceof net.minecraft.world.World" in handlerOut, handlerOut)
    }

    @Test
    fun `batch 31W bridges 1_16_5 client-only MathHelper overloads through dist-safe ModporterLegacyWorldCompat`() {
        val tempDir = temp.resolve("batch-31w")
        val src = tempDir.resolve("src/main/java/com/example/b31w")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31w", "name": "B31WMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleMath.java"),
            """
            package com.example.b31w;
            import net.minecraft.util.math.MathHelper;
            public class SampleMath {
                public static float compute(int ticks, double d, long l, float a, float b) {
                    int f = MathHelper.fastFloor(d);
                    long c = MathHelper.clamp(l, 0L, 10L);
                    boolean eq = MathHelper.epsilonEquals(a, b);
                    float mod = MathHelper.positiveModulo(a, 1.0f);
                    int col = MathHelper.rgb(1, 2, 3);
                    return (eq ? 1.0f : 0.0f) + f + c + mod + col + MathHelper.wrapDegrees(ticks);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val mathOut = Files.readString(src.resolve("SampleMath.java"))
        assertTrue("ModporterLegacyWorldCompat.wrapDegrees(ticks)" in mathOut, mathOut)
        assertTrue("ModporterLegacyWorldCompat.fastFloor(d)" in mathOut, mathOut)
        assertTrue("ModporterLegacyWorldCompat.clamp(l, 0L, 10L)" in mathOut, mathOut)
        assertTrue("ModporterLegacyWorldCompat.epsilonEquals(a, b)" in mathOut, mathOut)
        assertTrue("ModporterLegacyWorldCompat.positiveModulo(a, 1.0f)" in mathOut, mathOut)
        assertTrue("ModporterLegacyWorldCompat.rgb(1, 2, 3)" in mathOut, mathOut)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("public static int wrapDegrees(int value)" in compatOut, compatOut)
        assertTrue("public static long clamp(long num, long min, long max)" in compatOut, compatOut)
    }

    @Test
    fun `batch 31X non-egg queued and static registerModEntity entities default to MISC unless upgraded by registerEgg or addSpawn`() {
        val tempDir = temp.resolve("batch-31x")
        val src = tempDir.resolve("src/main/java/com/example/b31x")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31x", "name": "B31XMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("B31XMod.java"),
            """
            package com.example.b31x;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EnumCreatureType;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.world.biome.Biome;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            import net.minecraftforge.fml.common.registry.EntityRegistry;
            @Mod(modid = "b31x", name = "B31XMod", version = "1.0.0")
            public class B31XMod {
                @Mod.Instance("b31x")
                public static B31XMod instance;
                @Mod.EventHandler
                public void preInit(FMLPreInitializationEvent event) {
                    reg(SampleTechMob.class, "tech_mob", 0);
                    reg(SampleEggedHelperMob.class, "egged_helper_mob", 1);
                    EntityRegistry.registerEgg(new ResourceLocation("b31x", "egged_helper_mob"), 0x111111, 0x222222);
                    EntityRegistry.registerModEntity(new ResourceLocation("b31x", "static_spawned_mob"), SampleStaticSpawnedMob.class, "static_spawned_mob", 2, this, 64, 3, true);
                    EntityRegistry.addSpawn(SampleStaticSpawnedMob.class, 10, 1, 2, EnumCreatureType.MONSTER, (Biome) null);
                    EntityRegistry.registerModEntity(new ResourceLocation("b31x", "static_tech_mob"), SampleStaticTechMob.class, "static_tech_mob", 3, this, 64, 3, true);
                }
                private static void reg(Class<? extends Entity> cls, String name, int id) {
                    EntityRegistry.registerModEntity(new ResourceLocation("b31x", name), cls, name, id, instance, 64, 3, true);
                }
            }
            """.trimIndent(),
        )
        for (clsName in listOf("SampleTechMob", "SampleEggedHelperMob", "SampleStaticSpawnedMob", "SampleStaticTechMob")) {
            Files.writeString(
                src.resolve("$clsName.java"),
                """
                package com.example.b31x;
                import net.minecraft.entity.passive.EntityAnimal;
                import net.minecraft.entity.EntityAgeable;
                import net.minecraft.world.World;
                public class $clsName extends EntityAnimal {
                    public $clsName(World world) { super(world); }
                    @Override public EntityAgeable createChild(EntityAgeable ageable) { return null; }
                }
                """.trimIndent(),
            )
        }

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val registrar = Files.readString(src.resolve("ModporterModBusRegistrations.java"))
        assertTrue("EGGED_ENTITY_RLS" in registrar && "QUEUED_ENTITY_REBUILDERS" in registrar, registrar)
        assertTrue("ENTITY_SPAWN_CLASSIFICATIONS" in registrar && "QUEUED_ENTITY_REBUILDERS_BY_CLASS" in registrar, registrar)
        assertTrue("(Boolean.TRUE.equals(EGGED_ENTITY_RLS.get(rl)) ? null : EntityClassification.MISC)" in registrar, registrar)
        assertTrue("queueSpawnEgg(rl, p, s);" in registrar && "queueEntity(rl, cls, modId, range, freq, vel);" in registrar, registrar)
        assertTrue("create(com.example.b31x.SampleStaticSpawnedMob::new, EntityClassification.MONSTER)" in registrar, registrar)
        assertTrue("EntityClassification cls_com_example_b31x_SampleStaticTechMob = ENTITY_SPAWN_CLASSIFICATIONS.get(com.example.b31x.SampleStaticTechMob.class);" in registrar, registrar)
        assertTrue("Boolean.TRUE.equals(EGGED_ENTITY_RLS.get(rl_com_example_b31x_SampleStaticTechMob)) ? EntityClassification.CREATURE : EntityClassification.MISC" in registrar, registrar)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("\"modporter.1165.entitySpawnClassifications\"" in compatOut, compatOut)
        assertTrue("\"modporter.1165.queuedEntityRebuildersByClass\"" in compatOut, compatOut)
    }

    @Test
    fun `batch 31Y guards onBlockAdded and onReplaced against same-block state transitions and passes AIR for explicit onBlockAdded calls`() {
        val tempDir = temp.resolve("batch-31y")
        val src = tempDir.resolve("src/main/java/com/example/b31y")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31y", "name": "B31YMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleStateBlock.java"),
            """
            package com.example.b31y;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public class SampleStateBlock extends Block {
                public SampleStateBlock() { super(Material.ROCK); }
                @Override
                public void onBlockAdded(World worldIn, BlockPos pos, IBlockState state) {
                    IBlockState oldState = worldIn.getBlockState(pos);
                    super.onBlockAdded(worldIn, pos, oldState);
                }
                @Override
                public void breakBlock(World worldIn, BlockPos pos, IBlockState state) {
                    IBlockState newState = worldIn.getBlockState(pos);
                    super.breakBlock(worldIn, pos, newState);
                }
                public static void trigger(Block blk, World worldIn, BlockPos pos, IBlockState st) {
                    blk.onBlockAdded(worldIn, pos, st);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val blockOut = Files.readString(src.resolve("SampleStateBlock.java"))
        assertTrue("BlockState modporterOldState, boolean isMoving" in blockOut || "net.minecraft.block.BlockState modporterOldState, boolean isMoving" in blockOut, blockOut)
        assertTrue("if (modporterOldState != null && modporterOldState.getBlock() == state.getBlock())" in blockOut, blockOut)
        assertTrue("super.onBlockAdded(state, worldIn, pos, modporterOldState, isMoving);" in blockOut, blockOut)
        assertTrue("BlockState modporterNewState, boolean isMoving" in blockOut || "net.minecraft.block.BlockState modporterNewState, boolean isMoving" in blockOut, blockOut)
        assertTrue("if (modporterNewState != null && state.getBlock() == modporterNewState.getBlock())" in blockOut, blockOut)
        assertTrue("super.onReplaced(state, worldIn, pos, modporterNewState, isMoving);" in blockOut, blockOut)
        assertTrue("super.onReplaced(newState, worldIn, pos, modporterNewState, isMoving);" in blockOut, blockOut)
        assertTrue("st.onBlockAdded(worldIn, pos, net.minecraft.block.Blocks.AIR.getDefaultState(), false)" in blockOut, blockOut)
    }

    @Test
    fun `batch 31Z ensures non-MISC MobEntity onInitialSpawn runs once in onAddedToWorld when neither onInitialSpawn nor readAdditional has run`() {
        val tempDir = temp.resolve("batch-31z")
        val src = tempDir.resolve("src/main/java/com/example/b31z")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31z", "name": "B31ZMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("ParentInitMob.java"),
            """
            package com.example.b31z;
            import javax.annotation.Nullable;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.IEntityLivingData;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.World;
            public class ParentInitMob extends EntityLiving {
                public ParentInitMob(World world) { super(world); }
                @Nullable
                @Override
                public IEntityLivingData onInitialSpawn(DifficultyInstance difficulty, @Nullable IEntityLivingData livingdata) {
                    return super.onInitialSpawn(difficulty, livingdata);
                }
                @Override
                public void readEntityFromNBT(NBTTagCompound compound) {
                    super.readEntityFromNBT(compound);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ChildInitMob.java"),
            """
            package com.example.b31z;
            import javax.annotation.Nullable;
            import net.minecraft.entity.IEntityLivingData;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.World;
            public class ChildInitMob extends ParentInitMob {
                public ChildInitMob(World world) { super(world); }
                @Nullable
                @Override
                public IEntityLivingData onInitialSpawn(DifficultyInstance difficulty, @Nullable IEntityLivingData livingdata) {
                    return super.onInitialSpawn(difficulty, livingdata);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("NoNbtInitMob.java"),
            """
            package com.example.b31z;
            import javax.annotation.Nullable;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.IEntityLivingData;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.World;
            public class NoNbtInitMob extends EntityLiving {
                public NoNbtInitMob(World world) { super(world); }
                public int getType() { return 0; }
                @Nullable
                @Override
                public IEntityLivingData onInitialSpawn(DifficultyInstance difficulty, @Nullable IEntityLivingData livingdata) {
                    return livingdata;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val parentOut = Files.readString(src.resolve("ParentInitMob.java"))
        assertTrue("protected boolean modporterSpawnInitialized = false;" in parentOut, parentOut)
        assertTrue("this.modporterSpawnInitialized = true;" in parentOut, parentOut)
        assertTrue("public void onAddedToWorld()" in parentOut, parentOut)
        assertTrue("EntityClassification.MISC" in parentOut, parentOut)
        assertTrue("public void readAdditional(net.minecraft.nbt.CompoundNBT compound)" in parentOut || "public void readAdditional(CompoundNBT compound)" in parentOut, parentOut)

        val childOut = Files.readString(src.resolve("ChildInitMob.java"))
        assertFalse("protected boolean modporterSpawnInitialized" in childOut, childOut)
        assertFalse("onAddedToWorld()" in childOut, childOut)
        assertTrue("this.modporterSpawnInitialized = true;" in childOut, childOut)

        val noNbtOut = Files.readString(src.resolve("NoNbtInitMob.java"))
        assertTrue("protected boolean modporterSpawnInitialized = false;" in noNbtOut, noNbtOut)
        assertTrue("public void readAdditional(net.minecraft.nbt.CompoundNBT compound)" in noNbtOut, noNbtOut)
        assertTrue("super.readAdditional(compound);" in noNbtOut, noNbtOut)
        assertTrue("public void onAddedToWorld()" in noNbtOut, noNbtOut)
        assertTrue("((net.minecraft.entity.Entity) this).getType()" in noNbtOut, noNbtOut)
        assertTrue("public int getModEntityType()" in noNbtOut, noNbtOut)
        assertFalse("this.getModEntityType().getClassification()" in noNbtOut, noNbtOut)
    }

    @Test
    fun `batch 31AA rewrites 1_12_2 LootContext Builder build to all-optional LEGACY_LOOT_PARAMETER_SET and withNullableParameter`() {
        val tempDir = temp.resolve("batch-31aa")
        val src = tempDir.resolve("src/main/java/com/example/b31aa")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31aa", "name": "B31AAMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleLootRoller.java"),
            """
            package com.example.b31aa;
            import java.util.List;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.DamageSource;
            import net.minecraft.world.WorldServer;
            import net.minecraft.world.storage.loot.LootContext;
            import net.minecraft.world.storage.loot.LootTable;
            public class SampleLootRoller {
                public static List<ItemStack> roll(WorldServer world, LootTable table, Entity entity, EntityPlayer player, DamageSource src) {
                    LootContext.Builder builder = new LootContext.Builder(world)
                        .withLootedEntity(entity)
                        .withPlayer(player)
                        .withDamageSource(src);
                    return table.generateLootForPools(world.rand, builder.build());
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleLootRoller.java"))
        assertTrue("withNullableParameter(net.minecraft.loot.LootParameters.THIS_ENTITY" in out, out)
        assertTrue("withNullableParameter(net.minecraft.loot.LootParameters.LAST_DAMAGE_PLAYER" in out, out)
        assertTrue("withNullableParameter(net.minecraft.loot.LootParameters.DAMAGE_SOURCE" in out, out)
        assertTrue("ModporterLegacyWorldCompat.LEGACY_LOOT_PARAMETER_SET" in out, out)
        assertFalse("LootParameterSets.ENTITY" in out, out)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("LEGACY_LOOT_PARAMETER_SET" in compatOut, compatOut)
        assertTrue(".optional(net.minecraft.loot.LootParameters.THIS_ENTITY)" in compatOut, compatOut)
        assertTrue(".optional(net.minecraft.loot.LootParameters.ORIGIN)" in compatOut, compatOut)
        assertTrue(".optional(net.minecraft.loot.LootParameters.DAMAGE_SOURCE)" in compatOut, compatOut)
    }

    @Test
    fun `batch 31AB guards BlockNamedItem and null-block BlockItem methods against null getBlock`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ab")
        val src = tempDir.resolve("src/main/java/com/example/b31ab")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31ab", "name": "B31ABMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("NullBlockSeeds.java"),
            """
            package com.example.b31ab;
            import net.minecraft.item.ItemSeeds;
            public class NullBlockSeeds extends ItemSeeds {
                public NullBlockSeeds() {
                    super(null, null);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomTooltipSeeds.java"),
            """
            package com.example.b31ab;
            import java.util.List;
            import javax.annotation.Nullable;
            import net.minecraft.client.util.ITooltipFlag;
            import net.minecraft.creativetab.CreativeTabs;
            import net.minecraft.item.ItemSeeds;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.NonNullList;
            import net.minecraft.world.World;
            public class CustomTooltipSeeds extends ItemSeeds {
                public CustomTooltipSeeds() {
                    super(null, null);
                }
                @Override
                public void getSubItems(CreativeTabs tab, NonNullList<ItemStack> items) {
                    super.getSubItems(tab, items);
                }
                @Override
                public void addInformation(ItemStack stack, @Nullable World worldIn, List<String> tooltip, ITooltipFlag flagIn) {
                    super.addInformation(stack, worldIn, tooltip, flagIn);
                    tooltip.add("extra");
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("NullBlockItem.java"),
            """
            package com.example.b31ab;
            import net.minecraft.item.ItemBlock;
            public class NullBlockItem extends ItemBlock {
                public NullBlockItem() {
                    super(null);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val seedsOut = Files.readString(src.resolve("NullBlockSeeds.java"))
        assertTrue("public void fillItemGroup(" in seedsOut, seedsOut)
        assertTrue("if (this.getBlock() == null)" in seedsOut, seedsOut)
        assertTrue("items.add(new net.minecraft.item.ItemStack(this));" in seedsOut, seedsOut)
        assertTrue("@net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)" in seedsOut, seedsOut)
        assertTrue("public void addInformation(" in seedsOut, seedsOut)
        assertTrue("public void addToBlockToItemMap(" in seedsOut, seedsOut)
        assertTrue("public void removeFromBlockToItemMap(" in seedsOut, seedsOut)
        assertFalse("getTranslationKey(" in seedsOut, seedsOut)

        val customOut = Files.readString(src.resolve("CustomTooltipSeeds.java"))
        assertEquals(1, Regex("void fillItemGroup\\(").findAll(customOut).count(), customOut)
        assertEquals(1, Regex("void addInformation\\(").findAll(customOut).count(), customOut)
        assertTrue("if (this.getBlock() == null)" in customOut, customOut)
        assertTrue("if (this.getBlock() != null)" in customOut, customOut)
        assertTrue("super.fillItemGroup(tab, items);" in customOut, customOut)
        assertTrue("super.addInformation(stack, worldIn, tooltip, flagIn);" in customOut, customOut)

        val itemBlockOut = Files.readString(src.resolve("NullBlockItem.java"))
        assertTrue("public void fillItemGroup(" in itemBlockOut, itemBlockOut)
        assertTrue("public void addInformation(" in itemBlockOut, itemBlockOut)
        assertTrue("public void addToBlockToItemMap(" in itemBlockOut, itemBlockOut)
        assertTrue("public void removeFromBlockToItemMap(" in itemBlockOut, itemBlockOut)
        assertTrue("public String getTranslationKey()" in itemBlockOut, itemBlockOut)
        assertTrue("this.getDefaultTranslationKey()" in itemBlockOut, itemBlockOut)
    }

    @Test
    fun `batch 31AC filters ModelBakeEvent legacy IRegistry wrapper keys by ModelResourceLocation`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ac")
        val src = tempDir.resolve("src/main/java/com/example/b31ac")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31ac", "name": "B31ACMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("ModelBakeWithIRegistry.java"),
            """
            package com.example.b31ac;
            import net.minecraft.client.renderer.block.model.IBakedModel;
            import net.minecraft.client.renderer.block.model.ModelResourceLocation;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.registry.IRegistry;
            import net.minecraftforge.client.event.ModelBakeEvent;
            public class ModelBakeWithIRegistry {
                public void bake(ModelBakeEvent event) {
                    IRegistry<ModelResourceLocation, IBakedModel> reg = event.getModelRegistry();
                    for (ModelResourceLocation key : reg.getKeys()) {
                        reg.getObject(key);
                    }
                    IRegistry<ResourceLocation, IBakedModel> rawReg = event.getModelRegistry();
                    rawReg.getKeys();
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ModelBakeDirectKeys.java"),
            """
            package com.example.b31ac;
            import net.minecraft.client.renderer.block.model.ModelResourceLocation;
            import net.minecraftforge.client.event.ModelBakeEvent;
            public class ModelBakeDirectKeys {
                public void bake(ModelBakeEvent event) {
                    for (ModelResourceLocation key : event.getModelRegistry().getKeys()) {
                    }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val regOut = Files.readString(src.resolve("ModelBakeWithIRegistry.java"))
        assertTrue(
            "ModporterLegacyRegistries.wrapMap(event.getModelRegistry(), net.minecraft.client.renderer.model.ModelResourceLocation.class)" in regOut,
            regOut,
        )
        assertFalse("(java.util.Map)" in regOut, regOut)
        assertTrue("ModporterLegacyRegistries.wrapMap(event.getModelRegistry())" in regOut, regOut)

        val directOut = Files.readString(src.resolve("ModelBakeDirectKeys.java"))
        assertTrue(
            "ModporterLegacyRegistries.wrapMap(event.getModelRegistry(), net.minecraft.client.renderer.model.ModelResourceLocation.class).getKeys()" in directOut,
            directOut,
        )

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyRegistries.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("wrapMap(@Nullable final java.util.Map<?, V> map, final Class<K> keyType)" in compatOut, compatOut)
        assertTrue("if (keyType.isInstance(key))" in compatOut, compatOut)
        assertTrue("filtered.add(keyType.cast(key));" in compatOut, compatOut)
        assertFalse("ModelResourceLocation" in compatOut, compatOut)
    }

    @Test
    fun `batch 31AD delegates RealmsBridge notifications and switchToRealms via RealmsBridgeScreen instead of returning parent`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ad")
        val src = tempDir.resolve("src/main/java/com/example/b31ad")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31ad", "name": "B31ADMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleMenu.java"),
            """
            package com.example.b31ad;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.realms.RealmsBridge;
            public class SampleMenu extends GuiScreen {
                private GuiScreen realmsNotification;
                @Override
                public void initGui() {
                    RealmsBridge bridge = new RealmsBridge();
                    this.realmsNotification = bridge.getNotificationScreen(this);
                }
                public void openRealms() {
                    new RealmsBridge().switchToRealms(this);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("new net.minecraft.realms.RealmsBridgeScreen().func_231394_a_(screen);" in compatOut, compatOut)
        assertTrue("return new net.minecraft.realms.RealmsBridgeScreen().func_239555_b_(parent);" in compatOut, compatOut)
        val realmsBlock = compatOut.substringAfter("public static class RealmsBridge").substringBefore("public static class TileEntityFlowerPot")
        assertFalse("return parent;" in realmsBlock, realmsBlock)
    }

    @Test
    fun `batch 31AE snapshots BufferBuilder on finishDrawing-reset and avoids destructive getNextBuffer calls`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ae")
        val src = tempDir.resolve("src/main/java/com/example/b31ae")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31ae", "name": "B31AEMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleVboUploader.java"),
            """
            package com.example.b31ae;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.Tessellator;
            import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
            import net.minecraft.client.renderer.vertex.VertexBuffer;
            public class SampleVboUploader {
                public void upload(VertexBuffer vbo) {
                    BufferBuilder buf = Tessellator.getInstance().getBuffer();
                    buf.begin(7, DefaultVertexFormats.POSITION);
                    buf.finishDrawing();
                    buf.reset();
                    vbo.bufferData(buf.getByteBuffer());
                    BufferBuilder other = Tessellator.getInstance().getBuffer();
                    other.reset();
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val uploaderOut = Files.readString(src.resolve("SampleVboUploader.java"))
        assertTrue("ModporterLegacyModels.resetBuffer(buf)" in uploaderOut, uploaderOut)
        assertTrue("ModporterLegacyModels.getByteBuffer(buf)" in uploaderOut, uploaderOut)
        assertTrue("other.reset();" in uploaderOut, uploaderOut)
        assertFalse("resetBuffer(other)" in uploaderOut, uploaderOut)

        val modelsPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyModels.java" }.findFirst().orElseThrow()
        }
        val modelsOut = Files.readString(modelsPath)
        assertTrue("public static void resetBuffer(" in modelsOut, modelsOut)
        assertTrue("snapshotBufferBytes(" in modelsOut, modelsOut)
        assertTrue("builder.byteBuffer" in modelsOut, modelsOut)
        assertTrue("builder.drawMode" in modelsOut, modelsOut)
        assertTrue("builder.vertexCount" in modelsOut, modelsOut)
        assertTrue("builder.discard();" in modelsOut, modelsOut)
        assertFalse("builder.getNextBuffer()" in modelsOut, modelsOut)

        val atCfg = Files.readString(tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg"))
        for (srg in listOf(
            "field_179001_a",
            "field_179006_k",
            "field_178997_d",
            "field_227821_i_",
            "field_227822_j_",
            "field_227823_k_",
            "field_227824_l_",
            "field_227825_m_",
        )) {
            assertTrue("net.minecraft.client.renderer.BufferBuilder $srg" in atCfg, atCfg)
        }
    }

    @Test
    fun `batch 31AF prevents NodeProcessor self-recursion and enforces non-null FluidHandlerItemStack getFluid`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31af")
        val src = tempDir.resolve("src/main/java/com/example/b31af")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid": "b31af", "name": "B31AFMod", "version": "1.0.0"}]""".trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleFlyingProcessor.java"),
            """
            package com.example.b31af;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.pathfinding.NodeProcessor;
            import net.minecraft.pathfinding.PathNodeType;
            import net.minecraft.pathfinding.PathPoint;
            import net.minecraft.world.IBlockAccess;
            public class SampleFlyingProcessor extends NodeProcessor {
                @Override public PathPoint getStart() { return null; }
                @Override public PathPoint getPathPointToCoords(double x, double y, double z) { return this.openPoint((int) x, (int) y, (int) z); }
                @Override public int findPathOptions(PathPoint[] opts, PathPoint cur, PathPoint target, float max) { return 0; }
                @Override public PathNodeType getPathNodeType(IBlockAccess access, int x, int y, int z, EntityLiving mob, int xs, int ys, int zs, boolean bd, boolean ed) { return PathNodeType.OPEN; }
                @Override public PathNodeType getPathNodeType(IBlockAccess access, int x, int y, int z) { return PathNodeType.OPEN; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleWalkProcessor.java"),
            """
            package com.example.b31af;
            import java.util.EnumSet;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.pathfinding.PathNodeType;
            import net.minecraft.pathfinding.WalkNodeProcessor;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.world.IBlockAccess;
            public class SampleWalkProcessor extends WalkNodeProcessor {
                @Override public PathNodeType getPathNodeType(IBlockAccess access, int x, int y, int z) {
                    return this.getPathNodeType(access, x, y, z, EnumSet.noneOf(EnumFacing.class), null);
                }
                protected PathNodeType getPathNodeType(IBlockAccess access, int x, int y, int z, EnumSet<EnumFacing> ex, EnumSet<EnumFacing> found) {
                    return PathNodeType.WALKABLE;
                }
                @Override public PathNodeType getPathNodeType(IBlockAccess access, int x, int y, int z, EntityLiving mob, int xs, int ys, int zs, boolean bd, boolean ed) {
                    return this.getFloorNodeType(access, x, y, z);
                }
                public PathNodeType createAnon() {
                    SampleWalkProcessor anon = new SampleWalkProcessor() {
                        @Override public PathNodeType getPathNodeType(IBlockAccess access, int x, int y, int z) {
                            return super.getPathNodeType(access, x, y, z);
                        }
                    };
                    return anon.getFloorNodeType(null, 0, 0, 0);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleFluidItem.java"),
            """
            package com.example.b31af;
            import javax.annotation.Nullable;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.capability.templates.FluidHandlerItemStackSimple;
            public class SampleFluidItem extends Item {
                @Nullable
                public FluidStack getFluid(ItemStack stack) { return null; }
                private FluidStack helper() { return null; }
                private class Handler extends FluidHandlerItemStackSimple {
                    public Handler(ItemStack stack, int cap) { super(stack, cap); }
                    @Nullable @Override public FluidStack getFluid() {
                        if (this.container.isEmpty()) {
                            return null;
                        }
                        return helper();
                    }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val flyingOut = Files.readString(src.resolve("SampleFlyingProcessor.java"))
        assertTrue("this.modporterLegacyPathPointToCoords(x, y, z)" in flyingOut, flyingOut)
        assertFalse("= this.func_224768_a(x, y, z)" in flyingOut, flyingOut)
        assertTrue("public PathNodeType determineNodeType(" in flyingOut, flyingOut)
        assertTrue("public PathNodeType getFloorNodeType(" in flyingOut, flyingOut)
        assertFalse("return this.determineNodeType(" in flyingOut, flyingOut)
        assertFalse("return this.getFloorNodeType(" in flyingOut, flyingOut)

        val walkOut = Files.readString(src.resolve("SampleWalkProcessor.java"))
        assertTrue("public PathNodeType getFloorNodeType(IBlockReader access, int x, int y, int z)" in walkOut, walkOut)
        assertTrue("protected PathNodeType getPathNodeType(IBlockReader access, int x, int y, int z, EnumSet<Direction> ex, EnumSet<Direction> found)" in walkOut, walkOut)
        assertTrue("public PathNodeType determineNodeType(IBlockReader access, int x, int y, int z, MobEntity mob" in walkOut, walkOut)
        assertFalse(Regex("@Override\\s+public PathNodeType getPathNodeType\\(").containsMatchIn(walkOut), walkOut)
        assertTrue("super.getFloorNodeType(access, x, y, z)" in walkOut, walkOut)

        val fluidOut = Files.readString(src.resolve("SampleFluidItem.java"))
        assertTrue("public FluidStack getFluid(ItemStack stack) {\n        return null;\n    }" in fluidOut || "public FluidStack getFluid(ItemStack stack) {\r\n        return null;\r\n    }" in fluidOut, fluidOut)
        assertTrue("return net.minecraftforge.fluids.FluidStack.EMPTY;" in fluidOut, fluidOut)
        assertTrue("ModporterLegacyFluids.nonNullFluidStack(helper())" in fluidOut, fluidOut)

        val fluidsCompatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyFluids.java" }.findFirst().orElseThrow()
        }
        val fluidsCompatOut = Files.readString(fluidsCompatPath)
        assertTrue("public static net.minecraftforge.fluids.FluidStack nonNullFluidStack(" in fluidsCompatOut, fluidsCompatOut)
    }

    @Test
    fun `batch 31AG rewrites blocks atlas comparisons and pre-stitch sprite registration`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ag")
        val src = tempDir.resolve("src/main/java/com/example/stitch")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"samplemod","name":"Sample Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.stitch;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "samplemod", name = "Sample Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleAtlasCompare.java"),
            """
            package com.example.stitch;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.texture.TextureMap;
            import net.minecraftforge.client.event.TextureStitchEvent;
            public class SampleAtlasCompare {
                public boolean checkPre(TextureStitchEvent.Pre e, TextureMap map) {
                    boolean a = e.getMap() != Minecraft.getMinecraft().getTextureMapBlocks();
                    boolean b = Minecraft.getMinecraft().getTextureMapBlocks() == map;
                    boolean c = e.getMap().equals(Minecraft.getMinecraft().getTextureMapBlocks());
                    boolean d = Minecraft.getMinecraft().getTextureMapBlocks() != null;
                    return a && b && c && d;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SamplePrePostStitch.java"),
            """
            package com.example.stitch;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.client.event.TextureStitchEvent;
            public class SamplePrePostStitch {
                public TextureAtlasSprite onPre(TextureStitchEvent.Pre e, ResourceLocation rl) {
                    TextureAtlasSprite s = e.getMap().registerSprite(rl);
                    return s;
                }
                public TextureAtlasSprite onPost(TextureStitchEvent.Post e, ResourceLocation rl) {
                    TextureAtlasSprite s = e.getMap().registerSprite(rl);
                    return s;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val compareOut = Files.readString(src.resolve("SampleAtlasCompare.java"))
        assertTrue("(!com.example.stitch.ModporterLegacyModels.isBlocksTextureAtlas(e.getMap()))" in compareOut, compareOut)
        assertTrue("com.example.stitch.ModporterLegacyModels.isBlocksTextureAtlas(map)" in compareOut, compareOut)
        assertTrue("boolean c = com.example.stitch.ModporterLegacyModels.isBlocksTextureAtlas(e.getMap());" in compareOut, compareOut)
        assertTrue("getTextureManager().getTexture(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE)) != null" in compareOut, compareOut)

        val stitchOut = Files.readString(src.resolve("SamplePrePostStitch.java"))
        assertTrue("ModporterLegacyModels.registerAndGetSprite(e, rl)" in stitchOut, stitchOut)
        assertTrue("ModporterLegacyModels.registerAndGetSprite(e.getMap(), rl)" in stitchOut, stitchOut)

        val modelsCompatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyModels.java" }.findFirst().orElseThrow()
        }
        val modelsCompatOut = Files.readString(modelsCompatPath)
        assertTrue("public static boolean isBlocksTextureAtlas(" in modelsCompatOut, modelsCompatOut)
        assertTrue("private static final class PreStitchAtlasSprite extends LegacyTextureAtlasSprite" in modelsCompatOut, modelsCompatOut)
        assertTrue("resolveOrCreatePreStitchSprite(" in modelsCompatOut, modelsCompatOut)
    }

    @Test
    fun `fqnRenames loads authoritative class-renames tsv table`() {
        val renames = Forge1122TypeAndMemberMap.fqnRenames
        assertEquals("net.minecraft.block.BlockState", renames["net.minecraft.block.state.IBlockState"])
        assertEquals("net.minecraft.nbt.CompoundNBT", renames["net.minecraft.nbt.NBTTagCompound"])
        assertEquals("net.minecraft.block.RotatedPillarBlock", renames["net.minecraft.block.BlockLog"])
        assertEquals("net.minecraft.block.RotatedPillarBlock", renames["net.minecraft.block.BlockOldLog"])
        assertEquals("net.minecraft.block.RotatedPillarBlock", renames["net.minecraft.block.BlockRotatedPillar"])
        assertEquals("net.minecraft.block.Blocks", renames["net.minecraft.init.Blocks"])
        assertEquals("net.minecraft.world.chunk.Chunk.CreateEntityType", renames["net.minecraft.world.chunk.Chunk.EnumCreateEntityType"])
        assertTrue(renames.size >= 600, "Expected >= 600 loaded class renames, got ${renames.size}")
    }

    @Test
    fun `batch 31AH dispatches typed vanilla particle factories safely`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ah")
        val src = tempDir.resolve("src/main/java/com/example/particles")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"particlemod","name":"Particle Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.particles;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "particlemod", name = "Particle Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleParticleUse.java"),
            """
            package com.example.particles;
            import net.minecraft.client.particle.IParticleFactory;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.world.World;
            public class SampleParticleUse {
                public Particle make(IParticleFactory factory, World world, double x, double y, double z) {
                    return factory.createParticle(0, world, x, y, z, 0.0, 0.0, 0.0);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val modelsCompatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyModels.java" }.findFirst().orElseThrow()
        }
        val modelsCompatOut = Files.readString(modelsCompatPath)
        assertTrue("factory instanceof net.minecraft.client.particle.RedstoneParticle.Factory" in modelsCompatOut, modelsCompatOut)
        assertTrue("net.minecraft.particles.RedstoneParticleData.REDSTONE_DUST" in modelsCompatOut, modelsCompatOut)
        assertTrue("factory instanceof net.minecraft.client.particle.BreakingParticle.Factory" in modelsCompatOut, modelsCompatOut)
        assertTrue("net.minecraft.particles.ItemParticleData" in modelsCompatOut, modelsCompatOut)
        assertTrue("factory instanceof net.minecraft.client.particle.DiggingParticle.Factory" in modelsCompatOut, modelsCompatOut)
        assertTrue("factory instanceof net.minecraft.client.particle.FallingDustParticle.Factory" in modelsCompatOut, modelsCompatOut)
        assertTrue("net.minecraft.particles.BlockParticleData" in modelsCompatOut, modelsCompatOut)
    }

    @Test
    fun `batch 31AI renders legacy entity models immediately with active GL state and scale`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ai")
        val src = tempDir.resolve("src/main/java/com/example/models")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"modelmod","name":"Model Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.models;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "modelmod", name = "Model Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleModelRender.java"),
            """
            package com.example.models;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.entity.Entity;
            public class SampleModelRender {
                public void draw(ModelBase model, Entity entity) {
                    model.render(entity, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0625F);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val modelsCompatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyModels.java" }.findFirst().orElseThrow()
        }
        val modelsCompatOut = Files.readString(modelsCompatPath)
        assertTrue("GL11.GL_CURRENT_COLOR" in modelsCompatOut, modelsCompatOut)
        assertTrue("WorldVertexBufferUploader.draw(buf)" in modelsCompatOut, modelsCompatOut)
        assertTrue("scale / 0.0625F" in modelsCompatOut, modelsCompatOut)
        assertFalse("getEntityCutoutNoCull(net.minecraft.client.renderer.texture.MissingTextureSprite.getLocation())" in modelsCompatOut, modelsCompatOut)
        val atFile = tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        assertTrue(Files.isRegularFile(atFile), "Expected AT file for ModporterLegacyModels.mapUploadedSprites")
        assertTrue("field_94252_e" in Files.readString(atFile), Files.readString(atFile))
    }

    @Test
    fun `batch 31AJ propagates abstract packet handlers and legacy structure compat`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31aj")
        val src = tempDir.resolve("src/main/java/com/example/pkg")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"pkgmod","name":"Pkg Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.pkg;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "pkgmod", name = "Pkg Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("BasePacket.java"),
            """
            package com.example.pkg;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
            import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
            public abstract class BasePacket<REQ extends IMessage, REPLY extends IMessage> implements IMessage, IMessageHandler<REQ, REPLY> {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("PingPacket.java"),
            """
            package com.example.pkg;
            import io.netty.buffer.ByteBuf;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            public class PingPacket extends BasePacket<PingPacket, PingPacket> {
                private int value;
                public PingPacket() {}
                @Override public void fromBytes(ByteBuf buf) { this.value = buf.readInt(); }
                @Override public void toBytes(ByteBuf buf) { buf.writeInt(this.value); }
                @Override public PingPacket onMessage(PingPacket message, MessageContext ctx) {
                    applyValue(message);
                    return null;
                }
                private void applyValue(PingPacket message) {
                    System.out.println(message.value);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleVillage.java"),
            """
            package com.example.pkg;
            import java.util.List;
            import java.util.Random;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.storage.AnvilChunkLoader;
            import net.minecraft.world.chunk.storage.IChunkLoader;
            import net.minecraft.world.gen.structure.MapGenNetherBridge;
            import net.minecraft.world.gen.structure.MapGenStronghold;
            import net.minecraft.world.gen.structure.MapGenVillage;
            import net.minecraft.world.gen.structure.StructureComponent;
            import net.minecraft.world.gen.structure.StructureVillagePieces;
            import net.minecraftforge.fml.common.registry.VillagerRegistry.IVillageCreationHandler;
            public class SampleVillage extends StructureVillagePieces.Village implements IVillageCreationHandler {
                public MapGenNetherBridge bridge;
                public MapGenStronghold stronghold;
                public MapGenVillage village;
                public IChunkLoader loader(java.io.File dir) { return new AnvilChunkLoader(dir, null); }
                public void torch(World world, EnumFacing facing) { placeTorch(world, facing, 1, 2, 3, getBoundingBox()); }
                @Override public StructureVillagePieces.Village buildComponent(StructureVillagePieces.PieceWeight w, StructureVillagePieces.Start s, List<StructureComponent> l, Random r, int x, int y, int z, EnumFacing f, int t) { return null; }
                @Override public StructureVillagePieces.PieceWeight getVillagePieceWeight(Random r, int i) { return new StructureVillagePieces.PieceWeight(SampleVillage.class, 1, 1); }
                @Override public Class<?> getComponentClass() { return SampleVillage.class; }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val baseOut = Files.readString(src.resolve("BasePacket.java"))
        assertFalse("public static void encode(" in baseOut, baseOut)

        val pingOut = Files.readString(src.resolve("PingPacket.java"))
        assertTrue("public static void encode(PingPacket msg" in pingOut, pingOut)
        assertTrue("public static PingPacket decode(" in pingOut, pingOut)
        assertTrue("public static void handle(PingPacket message" in pingOut, pingOut)
        assertTrue("private static void applyValue(PingPacket message)" in pingOut, pingOut)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("class MapGenNetherBridge extends MapGenStructure" in compatOut, compatOut)
        assertTrue("class MapGenStronghold extends MapGenStructure" in compatOut, compatOut)
        assertTrue("class MapGenVillage extends MapGenStructure" in compatOut, compatOut)
        assertTrue("class StructureVillagePieces" in compatOut, compatOut)
        assertTrue("interface IVillageCreationHandler" in compatOut, compatOut)
        assertTrue("class AnvilChunkLoader implements IChunkLoader" in compatOut, compatOut)
        assertTrue("protected void placeTorch(" in compatOut, compatOut)
    }

    @Test
    fun `batch 31AK handles chunk compat, MapStorage factory, Biomes add, QUARTZ_ORE, and ModelBox quads AT`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31ak")
        val src = tempDir.resolve("src/main/java/com/example/world")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"worldmod","name":"World Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.world;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "worldmod", name = "World Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleWorld.java"),
            """
            package com.example.world;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.block.Block;
            import net.minecraft.init.Biomes;
            import net.minecraft.init.Blocks;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.BiomeDecorator;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.chunk.IChunkProvider;
            import net.minecraft.world.storage.MapStorage;
            import net.minecraft.world.storage.WorldSavedData;
            import net.minecraftforge.event.terraingen.ChunkGeneratorEvent;
            import net.minecraftforge.event.terraingen.OreGenEvent;
            public class SampleWorld {
                public Block quartz = Blocks.QUARTZ_ORE;
                public BiomeDecorator dec;
                public boolean check(IChunkProvider cp, Chunk chunk) {
                    chunk.setTerrainPopulated(true);
                    chunk.onLoad();
                    chunk.onUnload();
                    return cp.isChunkGeneratedAt(0, 0) && chunk.isTerrainPopulated();
                }
                public List<Biome> biomes() {
                    List<Biome> list = new ArrayList<>();
                    list.add(Biomes.FOREST);
                    return list;
                }
                public SampleData load(MapStorage storage, String id) {
                    return (SampleData) storage.getOrLoadData(SampleData.class, id);
                }
                public static class SampleData extends WorldSavedData {
                    public SampleData(String name) { super(name); }
                }
                public ChunkGeneratorEvent.ReplaceBiomeBlocks ev;
                public OreGenEvent.GenerateMinable.EventType ot = OreGenEvent.GenerateMinable.EventType.QUARTZ;
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleModel.java"),
            """
            package com.example.world;
            import net.minecraft.client.model.ModelBase;
            public class SampleModel {
                public void touch(ModelBase m) { m.render(null, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0625F); }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleWorld.java"))
        assertTrue("Blocks.NETHER_QUARTZ_ORE" in out, out)
        assertTrue("ModporterLegacyWorldCompat.isChunkGeneratedAt(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.isTerrainPopulated(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.setTerrainPopulated(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.chunkOnLoad(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.chunkOnUnload(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.resolveBiome(Biomes.FOREST)" in out, out)
        assertTrue("getOrLoadDataByName(SampleData::new, id)" in out, out)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("class ChunkGeneratorEvent" in compatOut, compatOut)
        assertTrue("class OreGenEvent" in compatOut, compatOut)
        assertTrue("id2ChunkMap = loadedChunks" in compatOut, compatOut)

        val atFile = tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        assertTrue(Files.isRegularFile(atFile))
        assertTrue("field_78254_i" in Files.readString(atFile), Files.readString(atFile))
    }

    @Test
    fun `batch 31AL rewrites gui text helpers, filled map, renderViewEntity, server sendMessage, LEAVES2, and own quadList`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31al")
        val src = tempDir.resolve("src/main/java/com/example/gui")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"guimod","name":"Gui Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.gui;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "guimod", name = "Gui Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleScreen.java"),
            """
            package com.example.gui;
            import net.minecraft.block.Block;
            import net.minecraft.client.gui.FontRenderer;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.renderer.GlStateManager;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.init.Blocks;
            import net.minecraft.init.Items;
            import net.minecraft.item.ItemStack;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.util.ChatAllowedCharacters;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.world.World;
            public class SampleScreen extends GuiScreen {
                public Block b = Blocks.LEAVES2;
                public String check(FontRenderer fr, RenderManager rm, MinecraftServer serv, ITextComponent msg, ItemStack stack, World w) {
                    GlStateManager.enableColorLogic();
                    GlStateManager.colorLogicOp(GlStateManager.LogicOp.OR_REVERSE);
                    GlStateManager.disableColorLogic();
                    serv.sendMessage(msg);
                    Items.FILLED_MAP.getMapData(stack, w);
                    w.getMapStorage().setData("x", null);
                    String clip = GuiScreen.getClipboardString();
                    GuiScreen.setClipboardString(clip);
                    boolean sh = SampleScreen.isShiftKeyDown();
                    boolean ok = ChatAllowedCharacters.isAllowedCharacter('a');
                    return fr.trimStringToWidth(clip, 10, sh && ok && rm.renderViewEntity != null);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomBox.java"),
            """
            package com.example.gui;
            import net.minecraft.client.model.TexturedQuad;
            public class CustomBox {
                private TexturedQuad[] quadList;
                public void flip() {
                    TexturedQuad[] q = this.quadList;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleScreen.java"))
        assertTrue("Blocks.ACACIA_LEAVES" in out, out)
        assertTrue("enableColorLogicOp()" in out, out)
        assertTrue("disableColorLogicOp()" in out, out)
        assertTrue("RenderSystem.logicOp(" in out, out)
        assertTrue("GlStateManager.LogicOp.OR_REVERSE" in out, out)
        assertTrue("Util.DUMMY_UUID" in out, out)
        assertTrue("FilledMapItem.getMapData(" in out, out)
        assertTrue("getMapStorage().setData(" in out || "getMapStorage(w).setData(" in out, out)
        assertTrue("keyboardListener.getClipboardString()" in out, out)
        assertTrue("keyboardListener.setClipboardString(" in out, out)
        assertTrue("Screen.hasShiftDown()" in out, out)
        assertTrue("SharedConstants.isAllowedCharacter('a')" in out, out)
        assertTrue("fr.getLineScrollOffset(" in out, out)
        assertTrue(".info.getRenderViewEntity()" in out, out)

        val boxOut = Files.readString(src.resolve("CustomBox.java"))
        assertFalse("toLegacyQuads(" in boxOut, boxOut)
    }

    @Test
    fun `batch 31AM adds DerivedWorldInfo, Biome helpers, DimensionManager, MerchantOffer, SaveDataMemoryStorage, and ServerConnectionFromClientEvent compat`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31am")
        val src = tempDir.resolve("src/main/java/com/example/dim")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"dimmod","name":"Dim Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.dim;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "dimmod", name = "Dim Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleDim.java"),
            """
            package com.example.dim;
            import java.util.Random;
            import net.minecraft.block.BlockFlower;
            import net.minecraft.item.ItemStack;
            import net.minecraft.village.MerchantRecipe;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.BiomeDecorator;
            import net.minecraft.world.gen.feature.WorldGenDungeons;
            import net.minecraft.world.storage.DerivedWorldInfo;
            import net.minecraft.world.storage.SaveDataMemoryStorage;
            import net.minecraft.world.storage.WorldInfo;
            import net.minecraftforge.common.DimensionManager;
            import net.minecraftforge.fml.common.network.FMLNetworkEvent.ServerConnectionFromClientEvent;
            public class SampleDim extends DerivedWorldInfo {
                public WorldGenDungeons dungeons = new WorldGenDungeons();
                public SaveDataMemoryStorage mem = new SaveDataMemoryStorage();
                public BlockFlower.EnumFlowerType flower = BlockFlower.EnumFlowerType.POPPY;
                public Biome.TempCategory temp = Biome.TempCategory.WARM;
                public ServerConnectionFromClientEvent connEv;
                public SampleDim(WorldInfo info) { super(info); }
                public int dimOps(Biome b, Random r) {
                    DimensionManager.unloadWorld(2);
                    DimensionManager.unregisterDimension(2);
                    DimensionManager.unregisterProviderType(2);
                    Object pt = DimensionManager.getProviderType(2);
                    BiomeDecorator d = b.decorator;
                    b.getRandomTreeFeature(r);
                    b.isHighHumidity();
                    return DimensionManager.getNextFreeDimId() + (pt != null && d != null ? 1 : 0);
                }
                public static class MyRecipe extends MerchantRecipe {
                    public MyRecipe(ItemStack a, ItemStack b) {
                        super(a, b);
                        increaseMaxTradeUses(3);
                        writeToTags();
                    }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleDim.java"))
        assertTrue("ModporterLegacyWorldCompat.DerivedWorldInfo" in out, out)
        assertTrue("ModporterLegacyLoader.unloadWorld(2)" in out, out)
        assertTrue("ModporterLegacyLoader.unregisterDimension(2)" in out, out)
        assertTrue("ModporterLegacyLoader.unregisterProviderType(2)" in out, out)
        assertTrue("ModporterLegacyLoader.getProviderType(2)" in out, out)
        assertTrue("ModporterLegacyLoader.getNextFreeDimId()" in out, out)
        assertTrue("getBiomeDecorator(b)" in out, out)
        assertTrue("getBiomeRandomTreeFeature(b, r)" in out, out)
        assertTrue("isBiomeHighHumidity(b)" in out, out)
        assertTrue("super(a, b, 7, 0, 0.05F);" in out, out)
        assertTrue("ModporterLegacyWorldCompat.increaseMaxTradeUses(this, 3)" in out, out)
        assertTrue("write();" in out, out)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("class DerivedWorldInfo implements net.minecraft.world.storage.IServerWorldInfo" in compatOut, compatOut)
        assertTrue("class SaveDataMemoryStorage extends MapStorage" in compatOut, compatOut)
        assertTrue("class WorldGenDungeons extends WorldGenerator" in compatOut, compatOut)
        assertTrue("interface ITradeList" in compatOut, compatOut)
        assertTrue("enum EnumFlowerType" in compatOut, compatOut)

        val loaderPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyLoader.java" }.findFirst().orElseThrow()
        }
        assertTrue("getMinecraftModContainer()" in Files.readString(loaderPath))

        val netPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyNetworkBridge.java" }.findFirst().orElseThrow()
        }
        assertTrue("class ServerConnectionFromClientEvent" in Files.readString(netPath))
    }

    @Test
    fun `batch 31AN de-reflects private values via AT and adds LootEntry, Villager, BannerTextures, and world helpers`(@TempDir temp: Path) {
        val tempDir = temp.resolve("batch-31an")
        val src = tempDir.resolve("src/main/java/com/example/an")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"anmod","name":"AN Mod","version":"1.0","mcversion":"1.12.2"}]""",
        )
        Files.writeString(
            src.resolve("SampleMod.java"),
            """
            package com.example.an;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "anmod", name = "AN Mod", version = "1.0")
            public class SampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleAN.java"),
            """
            package com.example.an;
            import java.util.Collection;
            import java.util.Random;
            import com.google.gson.JsonObject;
            import com.google.gson.JsonSerializationContext;
            import net.minecraft.block.Block;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.BannerTextures;
            import net.minecraft.client.renderer.color.BlockColors;
            import net.minecraft.client.renderer.color.IItemColor;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.passive.AbstractHorse;
            import net.minecraft.entity.passive.EntityVillager;
            import net.minecraft.init.Blocks;
            import net.minecraft.inventory.ContainerHorseChest;
            import net.minecraft.item.ItemGlassBottle;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.world.World;
            import net.minecraft.world.storage.loot.LootContext;
            import net.minecraft.world.storage.loot.LootEntry;
            import net.minecraft.world.storage.loot.conditions.LootCondition;
            import net.minecraftforge.fml.common.ObfuscationReflectionHelper;
            import net.minecraftforge.oredict.OreDictionary;
            public class SampleAN extends LootEntry {
                public Block red = Blocks.LIT_REDSTONE_ORE;
                public ResourceLocation tex = BannerTextures.BANNER_BASE_TEXTURE;
                public OreDictionary.OreRegisterEvent oreEv;
                public EntityVillager.ITradeList trades;
                public ItemGlassBottle bottle;
                public SampleAN(int w, int q, LootCondition[] c, String n) { super(w, q, c, n); }
                @Override public void addLoot(Collection<ItemStack> s, Random r, LootContext ctx) {}
                @Override protected void serialize(JsonObject j, JsonSerializationContext ctx) {}
                public void check(BlockColors bc, AbstractHorse h, EntityLiving e, World w, Object cp) {
                    Object m = ObfuscationReflectionHelper.getPrivateValue(BlockColors.class, bc, 0);
                    ContainerHorseChest hc = ObfuscationReflectionHelper.getPrivateValue(AbstractHorse.class, h, "horseChest", "field_110296_bG");
                    float[] hands = ObfuscationReflectionHelper.getPrivateValue(EntityLiving.class, e, "inventoryHandsDropChances", "field_82174_bp");
                    ObfuscationReflectionHelper.setPrivateValue(World.class, w, cp, "chunkProvider", "field" + "_73020_y");
                    w.areAllPlayersAsleep();
                    Minecraft.getMinecraft().loadWorld(null);
                    IItemColor ic = new IItemColor() {
                        @Override public int getColorFromItemstack(ItemStack st, int idx) { return 0; }
                    };
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleAN.java"))
        assertTrue("ModporterLegacyWorldCompat.LegacyLootEntry" in out, out)
        assertTrue("Blocks.REDSTONE_ORE" in out, out)
        assertTrue("ModporterLegacyModels.BannerTextures" in out, out)
        assertTrue("ModporterLegacyWorldCompat.OreDictionary.OreRegisterEvent" in out, out)
        assertTrue("ModporterLegacyWorldCompat.ITradeList" in out, out)
        assertTrue("GlassBottleItem" in out, out)
        assertTrue("Inventory hc =" in out, out)
        assertTrue(").colors" in out, out)
        assertTrue(").horseChest" in out, out)
        assertTrue(").inventoryHandsDropChances" in out, out)
        assertTrue("ModporterLegacyWorldCompat.setChunkProvider(" in out, out)
        assertFalse("ObfuscationReflectionHelper.getPrivateValue" in out, out)
        assertFalse("ObfuscationReflectionHelper.setPrivateValue" in out, out)
        assertTrue("getColor(" in out, out)
        assertTrue("((net.minecraft.client.world.ClientWorld) null)" in out, out)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertFalse("return new MapStorage(null);" in compatOut, compatOut)
        assertTrue("class LegacyLootEntry" in compatOut, compatOut)
        assertTrue("class GetWaterColor" in compatOut, compatOut)

        val atFile = tempDir.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        val atOut = Files.readString(atFile)
        assertTrue("field_186725_a" in atOut, atOut)
        assertTrue("field_110296_bG" in atOut, atOut)
        assertTrue("field_82174_bp" in atOut, atOut)
    }

    @Test
    fun `batch 31AO generic rules preserve custom overloads and fix 1_16_5 signatures`() {
        val tempDir = Files.createTempDirectory(this.temp, "mp-batch31ao")
        val src = tempDir.resolve("src/main/java/com/example/ao")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"exampleao","name":"ExampleAO","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("ExampleMod.java"),
            """
            package com.example.ao;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "exampleao", name = "ExampleAO", version = "1.0.0")
            public class ExampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("GuiUtils.java"),
            """
            package com.example.ao;
            public class GuiUtils {
                public static void drawGradientRect(float x1, float y1, float x2, float y2, int c1, int c2, float z) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomInv.java"),
            """
            package com.example.ao;
            import net.minecraft.util.EnumFacing;
            public class CustomInv {
                public boolean hasCapability(EnumFacing facing) { return true; }
                public Object getCapability(EnumFacing facing) { return this; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleAO.java"),
            """
            package com.example.ao;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.gui.GuiOptionButton;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.client.model.ModelRenderer;
            import net.minecraft.client.renderer.color.IItemColor;
            import net.minecraft.client.renderer.color.ItemColors;
            import net.minecraft.client.util.ITooltipFlag;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.inventory.Container;
            import net.minecraft.inventory.IInventory;
            import net.minecraft.inventory.Slot;
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.ChunkPrimer;
            import net.minecraft.world.storage.WorldSavedData;
            import net.minecraftforge.common.model.TRSRTransformation;
            import net.minecraftforge.event.ForgeEventFactory;
            import net.minecraftforge.event.entity.player.ItemTooltipEvent;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.FluidTank;
            import net.minecraftforge.fml.common.network.FMLNetworkEvent;
            import net.minecraftforge.fml.common.registry.ForgeRegistries;
            import javax.vecmath.Vector3f;

            public class SampleAO extends Block {
                public CustomInv inv = new CustomInv();
                public SampleAO() { super(Material.ROCK); }
                @Override
                public Vec3d getFogColor(World world, BlockPos pos, IBlockState state, Entity entity, Vec3d originalColor, float partialTicks) {
                    return super.getFogColor(world, pos, state, entity, originalColor, partialTicks);
                }
                public void checks(MinecraftServer serv, EntityPlayerMP mp, World world, BlockPos pos, Entity bolt, Slot slot, IInventory iinv, ItemColors ic, WorldSavedData wsd, FMLNetworkEvent.ServerConnectionFromClientEvent ev) {
                    GuiUtils.drawGradientRect(0, 0, 10, 10, 0, 0, 1.0F);
                    boolean hc = inv.hasCapability(EnumFacing.UP);
                    Object gc = inv.getCapability(EnumFacing.UP);
                    world.weatherEffects.add(bolt);
                    double reach = mp.interactionManager.getBlockReachDistance();
                    int perm = serv.getPlayerList().getOppedPlayers().getPermissionLevel(mp.getGameProfile());
                    Object reg = ForgeRegistries.VILLAGER_PROFESSIONS;
                    Object h = ev.getHandler();
                    boolean same = slot.isHere(iinv, 0);
                    List<String> lines = new ArrayList<>();
                    ForgeEventFactory.onItemTooltip(ItemStack.EMPTY, mp, lines, ITooltipFlag.TooltipFlags.NORMAL);
                    ItemTooltipEvent tev = new ItemTooltipEvent(ItemStack.EMPTY, mp, lines, ITooltipFlag.TooltipFlags.NORMAL);
                    NBTTagCompound tag = wsd.writeToNBT(new NBTTagCompound());
                    wsd.readFromNBT(tag);
                    setSeaLevel(10);
                    TRSRTransformation tr = new TRSRTransformation(null, null, new Vector3f(-1, 1, 1), null);
                    TRSRTransformation.quatFromXYZDegrees(new Vector3f(0, 90, 0));
                    ic.registerItemColorHandler(new IItemColor() {
                        @Override public int colorMultiplier(ItemStack stack, int tint) { return 0; }
                    }, this);
                    world.setTileEntity(pos, createTileEntity(world, getDefaultState()));
                    this.setHarvestLevel("pickaxe", 0);
                    GuiOptionButton btn = new GuiOptionButton(0, 1, 2, "OK");
                }
                public void setSeaLevel(int lvl) {}
                public static class MyTank extends FluidTank {
                    public MyTank(int cap) { super(cap); }
                    @Override public int fill(FluidStack resource, boolean doFill) { return super.fill(resource, doFill); }
                }
                public static class MyPrimer extends ChunkPrimer {
                    @Override public void setBlockState(int x, int y, int z, IBlockState st) {}
                }
                public static class MyTile extends TileEntity {
                    public void die() { this.tileEntityInvalid = true; }
                }
                public static class MyLink {
                    public NBTTagCompound getTagCompound() { return new NBTTagCompound(); }
                    public Object copyLink() { return this.getTagCompound(); }
                }
                public static class MyModel extends ModelBase {
                    ModelRenderer[] parts = new ModelRenderer[2];
                    public void setRotationAngles(float a, float b, float c, float d, float e, float f) {}
                    @Override public void render(Entity e, float f, float f1, float f2, float f3, float f4, float f5) {
                        for (int i = 0; i < parts.length; ++i) {
                            parts[i].render(f5);
                        }
                    }
                }
                public static class MyEntity extends Entity {
                    public MyEntity(World w) { super(w); }
                    @Override protected void entityInit() {}
                    @Override protected void readEntityFromNBT(NBTTagCompound tag) {}
                    @Override protected void writeEntityToNBT(NBTTagCompound tag) {}
                    public void clearWeb() { this.isInWeb = false; }
                }
                public static class MyDirector {
                    public void setSeaLevel(int v) {}
                    public static void use(MyDirector controller) { controller.setSeaLevel(49); }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleAO.java"))
        assertFalse("import com.example.ao.net;" in out, out)
        assertFalse("net.minecraftforge.fml.client.gui.GuiUtils.drawGradientRect" in out, out)
        assertTrue("inv.hasCapability(Direction.UP)" in out, out)
        assertTrue("inv.getCapability(Direction.UP)" in out, out)
        assertTrue("world.addEntity(bolt)" in out, out)
        assertTrue("ForgeMod.REACH_DISTANCE.get()" in out, out)
        assertTrue("serv.getPermissionLevel(mp.getGameProfile())" in out, out)
        assertTrue("ForgeRegistries.PROFESSIONS" in out, out)
        assertTrue("ev.getHandler()" in out, out)
        assertTrue("(slot).inventory ==" in out && "(slot).getSlotIndex() ==" in out, out)
        assertTrue("ModporterLegacyWorldCompat.onItemTooltip(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.createItemTooltipEvent(" in out, out)
        assertTrue("wsd.write(" in out && "wsd.read(" in out, out)
        assertTrue("getColor(ItemStack stack, int tint)" in out, out)
        assertTrue("createTileEntity(getDefaultState(), world)" in out, out)
        assertFalse("this.setHarvestLevel(\"pickaxe\", 0)" in out, out)
        assertTrue("return super.fill(resource, action);" in out, out)
        assertTrue("UpgradeData.EMPTY" in out, out)
        assertTrue("this.removed = true;" in out, out)
        assertTrue("this.getTagCompound()" in out, out)
        assertFalse("this.isInWeb = false;" in out, out)
        assertTrue("controller.setSeaLevel(49);" in out, out)
        assertTrue("for (int i = 0; i < parts.length; ++i)" in out, out)
        assertTrue("setRotationAngles(T entityIn," in out, out)
        assertTrue("getFogColor(BlockState state, net.minecraft.world.IWorldReader world, BlockPos pos" in out, out)
        assertTrue("super.getFogColor(state, world, pos" in out, out)

        val compatPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyWorldCompat.java" }.findFirst().orElseThrow()
        }
        val compatOut = Files.readString(compatPath)
        assertTrue("LootEntryManager.EMPTY" in compatOut, compatOut)
        assertFalse("LootEntries.EMPTY" in compatOut, compatOut)
        assertFalse("super.clearCurrentPositionBlocksUpwards" in compatOut, compatOut)
        val wpSection = compatOut.substringAfter("public static class WorldProvider {").substringBefore("public static class WorldProviderHell")
        assertEquals(1, Regex("""public long getWorldTime\(\)""").findAll(wpSection).count(), "Duplicate getWorldTime() in WorldProvider")
        assertTrue("class ChunkProviderServer extends net.minecraft.world.chunk.AbstractChunkProvider" in compatOut, compatOut)
        assertTrue("isPositionInStructure(" in compatOut, compatOut)
        assertTrue("chooseForgeProfession(" in compatOut, compatOut)
        assertTrue("asRecipeSerializer(" in compatOut, compatOut)
        assertTrue("public static ISaveHandler getSaveHandler(" in compatOut, compatOut)

        val modelsPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyModels.java" }.findFirst().orElseThrow()
        }
        val modelsOut = Files.readString(modelsPath)
        assertTrue("quatFromXYZDegrees(" in modelsOut, modelsOut)
        assertTrue("javax.vecmath.Quat4f leftRot" in modelsOut, modelsOut)
    }

    @Test
    fun `batch 31AP fixes residual Mystcraft non-upstream signatures`() {
        val tempDir = Files.createTempDirectory(this.temp, "mp-batch31ap")
        val src = tempDir.resolve("src/main/java/com/example/ap")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"exampleap","name":"ExampleAP","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("ExampleMod.java"),
            """
            package com.example.ap;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "exampleap", name = "ExampleAP", version = "1.0.0")
            public class ExampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomInv.java"),
            """
            package com.example.ap;
            import net.minecraft.util.EnumFacing;
            public class CustomInv {
                public Object getCapability(EnumFacing facing) { return this; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MyRecipe.java"),
            """
            package com.example.ap;
            import net.minecraft.inventory.InventoryCrafting;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.crafting.IRecipe;
            import net.minecraft.world.World;
            public class MyRecipe implements IRecipe {
                @Override public boolean matches(InventoryCrafting i, World w) { return false; }
                @Override public ItemStack getCraftingResult(InventoryCrafting i) { return ItemStack.EMPTY; }
                @Override public boolean canFit(int w, int h) { return true; }
                @Override public ItemStack getRecipeOutput() { return ItemStack.EMPTY; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MyProf.java"),
            """
            package com.example.ap;
            import net.minecraftforge.fml.common.registry.VillagerRegistry;
            public class MyProf extends VillagerRegistry.VillagerProfession {
                public MyProf() { super("exampleap:prof", "t", "z"); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleAP.java"),
            """
            package com.example.ap;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.client.model.ModelRenderer;
            import net.minecraft.entity.Entity;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.world.WorldServer;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.fluids.Fluid;
            import net.minecraftforge.fml.common.registry.ForgeRegistries;
            public class SampleAP extends TileEntity {
                public CustomInv inv = new CustomInv();
                public MyProf prof;
                public Fluid fl;
                public void check(WorldServer ws) {
                    WorldServer var4 = ws;
                    var4.setWorldTime(var4.getWorldTime() + 10L);
                    ForgeRegistries.VILLAGER_PROFESSIONS.register(prof);
                    queueForRegistration(new MyRecipe());
                }
                public static void queueForRegistration(Object o) {}
                @Override
                public <T> T getCapability(Capability<T> cap, EnumFacing facing) {
                    return (T) this.inv.getCapability(facing);
                }
                public static class MyModel extends ModelBase {
                    ModelRenderer[] parts = new ModelRenderer[2];
                    @Override public void render(Entity e, float f, float f1, float f2, float f3, float f4, float f5) {
                        super.render(e, f, f1, f2, f3, f4, f5);
                        for (int i = 0; i < parts.length; ++i) {
                            parts[i].render(f5);
                        }
                    }
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleAP.java"))
        assertFalse("this.inv.getCapability(facing)).orElse(null)" in out, out)
        assertFalse("super.render(matrixStackIn" in out, out)
        assertTrue("var4.setDayTime(" in out, out)
        assertTrue("ModporterLegacyWorldCompat.asRecipeSerializer(new MyRecipe())" in out, out)
        assertTrue("ModporterLegacyWorldCompat.registerVillagerProfession(prof)" in out, out)

        val fluidsPath = Files.walk(tempDir).use { stream ->
            stream.filter { it.fileName.toString() == "ModporterLegacyFluids.java" }.findFirst().orElseThrow()
        }
        val fluidsOut = Files.readString(fluidsPath)
        assertTrue("net.minecraft.util.math.BlockPos pos" in fluidsOut, fluidsOut)
    }

    @Test
    fun `batch 31AQ distinguishes ModelRenderer subclasses from standalone custom model renderers`() {
        val tempDir = Files.createTempDirectory(this.temp, "mp-batch31aq")
        val src = tempDir.resolve("src/main/java/com/example/aq")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"exampleaq","name":"ExampleAQ","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("ExampleMod.java"),
            """
            package com.example.aq;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "exampleaq", name = "ExampleAQ", version = "1.0.0")
            public class ExampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SubModelRenderer.java"),
            """
            package com.example.aq;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.client.model.ModelRenderer;
            public class SubModelRenderer extends ModelRenderer {
                public SubModelRenderer(ModelBase model) { super(model); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("StandaloneModelRenderer.java"),
            """
            package com.example.aq;
            public class StandaloneModelRenderer {
                public void render(float scale) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MyModel.java"),
            """
            package com.example.aq;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.entity.Entity;
            public class MyModel extends ModelBase {
                private SubModelRenderer subPart;
                private StandaloneModelRenderer standalonePart;
                public void drawExtra() {
                    subPart.render(0.0625F);
                    standalonePart.render(0.0625F);
                }
                @Override
                public void render(Entity e, float f, float f1, float f2, float f3, float f4, float f5) {
                    subPart.render(f5);
                    standalonePart.render(f5);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("MyModel.java"))
        assertTrue("subPart.render(matrixStackIn, bufferIn, packedLightIn, packedOverlayIn, red, green, blue, alpha);" in out, out)
        assertTrue("subPart.render(new com.mojang.blaze3d.matrix.MatrixStack()" in out, out)
        assertTrue("standalonePart.render(0.0625F);" in out, out)
        assertTrue("standalonePart.render(f5);" in out, out)
    }

    @Test
    fun `batch 31AR guards rotateAround, GameProfile getProperties, IFluidTankProperties, Guava Optional orNull, ItemStack ImmutableList getDisplayName, ClientCommandHandler registerCommand, and 5-arg TileEntityRendererDispatcher render`() {
        val tempDir = Files.createTempDirectory(this.temp, "mp-batch31ar")
        val src = tempDir.resolve("src/main/java/com/example/ar")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"examplear","name":"ExampleAR","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("ExampleMod.java"),
            """
            package com.example.ar;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "examplear", name = "ExampleAR", version = "1.0.0")
            public class ExampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("Orientation.java"),
            """
            package com.example.ar;
            public class Orientation {
                public enum HalfAxis { POS_Y, NEG_Y }
                public Orientation rotateAround(HalfAxis axis) { return this; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleCommand.java"),
            """
            package com.example.ar;
            import net.minecraft.command.CommandBase;
            import net.minecraft.command.ICommandSender;
            import net.minecraft.server.MinecraftServer;
            public class SampleCommand extends CommandBase {
                @Override public String getName() { return "sample"; }
                @Override public String getUsage(ICommandSender sender) { return "/sample"; }
                @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleCases.java"),
            """
            package com.example.ar;
            import com.google.common.base.Optional;
            import com.google.common.collect.ImmutableList;
            import com.google.common.collect.ImmutableMap;
            import com.mojang.authlib.GameProfile;
            import com.mojang.authlib.properties.PropertyMap;
            import java.util.List;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
            import net.minecraft.item.ItemStack;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraftforge.client.ClientCommandHandler;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.fluids.capability.IFluidTankProperties;
            public class SampleCases {
                public Orientation customRotate(Orientation o) {
                    return o.rotateAround(Orientation.HalfAxis.POS_Y);
                }
                public EnumFacing vanillaRotate(EnumFacing f) {
                    return f.rotateAround(EnumFacing.Axis.Y);
                }
                public PropertyMap profileProps(GameProfile profile) {
                    final PropertyMap properties = profile.getProperties();
                    return properties;
                }
                public ImmutableMap<?, ?> stateProps(IBlockState state) {
                    final ImmutableMap<?, ?> properties = state.getProperties();
                    return properties;
                }
                public IFluidTankProperties tankProps() {
                    return new IFluidTankProperties() {
                        @Override public FluidStack getContents() { return null; }
                        @Override public int getCapacity() { return 1000; }
                        @Override public boolean canFill() { return true; }
                        @Override public boolean canDrain() { return true; }
                        @Override public boolean canFillFluidType(FluidStack fluidStack) { return true; }
                        @Override public boolean canDrainFluidType(FluidStack fluidStack) { return true; }
                    };
                }
                public String guavaOptional(Optional<String> itemName) {
                    return itemName.orNull();
                }
                public List<String> stackNameStrings(ItemStack stack) {
                    return ImmutableList.of(stack.getDisplayName());
                }
                public List<ITextComponent> stackNameComponents(ItemStack stack) {
                    List<ITextComponent> list = ImmutableList.of(stack.getDisplayName());
                    return list;
                }
                public void registerClientCmd() {
                    ClientCommandHandler.instance.registerCommand(new SampleCommand());
                }
                public void renderTe(TileEntity te) {
                    TileEntityRendererDispatcher.instance.render(te, -0.5, -0.5, -0.5, 0.0F);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("SampleCases.java"))
        assertTrue("o.rotateAround(Orientation.HalfAxis.POS_Y);" in out, out)
        assertTrue("ModporterLegacyWorldCompat.rotateAround(f," in out, out)
        assertTrue("profile.getProperties();" in out, out)
        assertTrue("state.getValues();" in out, out)
        assertTrue("public boolean canFillFluidType(FluidStack fluidStack)" in out, out)
        assertTrue("isFluidValid(" !in out, out)
        assertTrue("itemName.orNull();" in out, out)
        assertTrue("ImmutableList.of(stack.getDisplayName().getString());" in out, out)
        assertTrue("List<ITextComponent> list = ImmutableList.of(stack.getDisplayName());" in out, out)
        assertTrue("ClientCommandHandler.instance.registerCommand(new SampleCommand());" in out, out)
        assertTrue("registerServerCommand(ModporterLegacyCommands.ClientCommandHandler.instance.getDispatcher()" !in out, out)
        assertTrue("TileEntityRendererDispatcher.instance.renderTileEntity(te, 0.0F, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource());" in out, out)

        val cmdCompat = Files.readString(src.resolve("ModporterLegacyCommands.java"))
        assertTrue("public CommandDispatcher<CommandSource> getDispatcher()" in cmdCompat, cmdCompat)
    }

    @Test
    fun `batch 31AS fixes resources applicability, catalog-replaced local project deps, inner-class posX shadowing, Predicates_and lambdas, WorldProvider getSpawnPoint, Property parseValue orNull, Class getName, POJO ternary getDisplayName, and Goal_Renderer_ItemRenderer_sendMessage_AttributeManager rules`() {
        val tempDir = Files.createTempDirectory(this.temp, "mp-batch31as")
        val src = tempDir.resolve("src/main/java/com/example/as")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"exampleas","name":"ExampleAS","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("ExampleMod.java"),
            """
            package com.example.as;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "exampleas", name = "ExampleAS", version = "1.0.0")
            public class ExampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ISpellTask.java"),
            """
            package com.example.as;
            public interface ISpellTask {
                boolean isInterruptible();
                void updateTask();
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("EntityAISpellImpl.java"),
            """
            package com.example.as;
            public class EntityAISpellImpl implements ISpellTask {
                @Override public boolean isInterruptible() { return true; }
                @Override public void updateTask() {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleEntity.java"),
            """
            package com.example.as;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.world.World;
            public class SampleEntity extends EntityLiving {
                public SampleEntity(World w) { super(w); }
                @Override
                protected void initEntityAI() {
                    new EntityAISpellImpl() {
                        @Override public boolean isInterruptible() { return false; }
                    };
                }
                class MoveTarget {
                    public double posX;
                    public double posY;
                    public double posZ;
                    public void set(double x, double y, double z) {
                        this.posX = x;
                        this.posY = y;
                        this.posZ = z;
                        double dx = this.posX - SampleEntity.this.posX;
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleTargetGoal.java"),
            """
            package com.example.as;
            import java.util.Comparator;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityCreature;
            import net.minecraft.entity.ai.EntityAINearestAttackableTarget;
            public class SampleTargetGoal extends EntityAINearestAttackableTarget<EntityCreature> {
                public SampleTargetGoal(EntityCreature creature) { super(creature, EntityCreature.class, true); }
                public static class Sorter implements Comparator<Entity> {
                    private final Entity entity;
                    public Sorter(Entity entityIn) { this.entity = entityIn; }
                    @Override public int compare(Entity a, Entity b) {
                        double d0 = this.entity.getDistanceSq(a);
                        double d1 = this.entity.getDistanceSq(b);
                        return Double.compare(d0, d1);
                    }
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleNode.java"),
            """
            package com.example.as;
            public class SampleNode {
                public String getDisplayName() { return "node"; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleRenderer.java"),
            """
            package com.example.as;
            import net.minecraft.client.renderer.entity.RenderLiving;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.client.model.ModelBase;
            import net.minecraft.util.ResourceLocation;
            public class SampleRenderer<T extends SampleEntity, M extends ModelBase> extends RenderLiving<T> {
                protected M entityModel;
                public SampleRenderer(RenderManager mgr, M model) { super(mgr, model, 0.5F); this.entityModel = model; }
                @Override protected ResourceLocation getEntityTexture(T entity) { return null; }
                public boolean checkRiding() { return this.entityModel.isRiding; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleCases.java"),
            """
            package com.example.as;
            import com.google.common.base.Optional;
            import com.google.common.base.Predicates;
            import net.minecraft.block.properties.IProperty;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.EntitySelectors;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.TextComponentString;
            import net.minecraft.world.World;
            import net.minecraftforge.event.entity.player.PlayerInteractEvent;
            public class SampleCases {
                public String clsName() { return SampleCases.class.getName(); }
                public String nodeName(SampleNode n, boolean flag) { return flag ? n.getDisplayName() : "none"; }
                public BlockPos spawnPt(World w) { return w.provider.getSpawnPoint(); }
                public Object propVal(IProperty<?> p, String s) { return p.parseValue(s).orNull(); }
                public String guavaOpt(Optional<String> o) { return o.orNull(); }
                public void spellTick(ISpellTask t) { t.updateTask(); }
                public void findEnts(World w, Entity p, BlockPos pos) {
                    w.getEntitiesInAABBexcluding(p, new AxisAlignedBB(pos), Predicates.and(EntitySelectors.IS_ALIVE, e -> e instanceof EntityLivingBase));
                }
                public void msgPlayer(PlayerInteractEvent.EntityInteract event) {
                    event.getEntityPlayer().sendMessage(new TextComponentString("hi"));
                }
                public void drawItem(EntityLivingBase e, ItemStack s) {
                    Minecraft.getInstance().getRenderItem().renderItem(e, s, ItemCameraTransforms.TransformType.NONE);
                }
                public void reapply(EntityLivingBase e, ItemStack s, EntityEquipmentSlot slot) {
                    e.getAttributeMap().applyAttributeModifiers(s.getAttributeModifiers(slot));
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ResourcesAndDatapackPass(null).isApplicable(tempDir))
        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val entityOut = Files.readString(src.resolve("SampleEntity.java"))
        assertTrue("this.posX = x;" in entityOut, entityOut)
        assertTrue("setRawPosition" !in entityOut, entityOut)
        assertTrue("SampleEntity.this.getPosX()" in entityOut, entityOut)
        assertTrue("public boolean isInterruptible()" in entityOut, entityOut)
        assertTrue("isPreemptible" !in entityOut, entityOut)

        val goalOut = Files.readString(src.resolve("SampleTargetGoal.java"))
        assertTrue("this.entity = entityIn;" in goalOut, goalOut)
        assertTrue("this.entity.getDistanceSq(a);" in goalOut, goalOut)
        assertTrue("goalOwner" !in goalOut, goalOut)

        val rendOut = Files.readString(src.resolve("SampleRenderer.java"))
        assertTrue("this.entityModel.isSitting" in rendOut, rendOut)

        val casesOut = Files.readString(src.resolve("SampleCases.java"))
        assertTrue("SampleCases.class.getName()" in casesOut, casesOut)
        assertTrue("n.getDisplayName()" in casesOut, casesOut)
        assertTrue("(n.getDisplayName()).getString()" !in casesOut, casesOut)
        assertTrue("worldProvider(w).getSpawnPoint()" in casesOut, casesOut)
        assertTrue("getWorldSpawnPoint(" !in casesOut, casesOut)
        assertTrue("p.parseValue(s).orElse(null)" in casesOut, casesOut)
        assertTrue("o.orNull()" in casesOut, casesOut)
        assertTrue("t.updateTask();" in casesOut, casesOut)
        assertTrue("((java.util.function.Predicate<net.minecraft.entity.Entity>) (e -> e instanceof LivingEntity)).test(modporterE)" in casesOut, casesOut)
        assertTrue("Util.DUMMY_UUID" in casesOut, casesOut)
        assertTrue("renderItem(e, s, ItemCameraTransforms.TransformType.NONE, false, new com.mojang.blaze3d.matrix.MatrixStack()" in casesOut, casesOut)
        assertTrue("reapplyModifiers(" in casesOut, casesOut)
    }

    @Test
    fun `batch 31AT guards non-channel getPacketFrom, GameProfile getProperties get, 1-arg Predicates_and, WorldRenderer markBlockRangeForRenderUpdate, non-dispatcher getRenderer, concrete BipedModel, renderers put, non-Entity processInitialInteract, MobileChunk setBlockState, BlockLog EnumAxis, project Block getUnlocalizedName, non-Forge Config class, HeightMapData dimension, and Guava Optional transform`() {
        val tempDir = Files.createTempDirectory(this.temp, "mp-batch31at")
        val src = tempDir.resolve("src/main/java/com/example/at")
        Files.createDirectories(src)
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"exampleat","name":"ExampleAT","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("ExampleMod.java"),
            """
            package com.example.at;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "exampleat", name = "ExampleAT", version = "1.0.0")
            public class ExampleMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("NetworkContext.java"),
            """
            package com.example.at;
            public class NetworkContext {
                public Object getPacketFrom(Object msg) { return msg; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MobileChunk.java"),
            """
            package com.example.at;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.util.math.BlockPos;
            public class MobileChunk {
                public void setBlockState(BlockPos pos, IBlockState state) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("HeightMapData.java"),
            """
            package com.example.at;
            public class HeightMapData {
                public int dimension;
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomArmorItem.java"),
            """
            package com.example.at;
            import net.minecraft.item.ItemArmor;
            public class CustomArmorItem extends ItemArmor {
                public CustomArmorItem() { super(ArmorMaterial.IRON, 0, null); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomArmorRenderer.java"),
            """
            package com.example.at;
            import net.minecraft.client.model.ModelBiped;
            public class CustomArmorRenderer<T extends CustomArmorItem> extends ModelBiped {
                public static CustomArmorRenderer<?> getRenderer(Class<? extends ItemArmorCompat> cls) { return null; }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ItemArmorCompat.java"),
            """
            package com.example.at;
            public class ItemArmorCompat {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("Config.java"),
            """
            package com.example.at;
            public class Config {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomBlock.java"),
            """
            package com.example.at;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            public class CustomBlock extends Block {
                public CustomBlock() { super(Material.ROCK); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleAtEntity.java"),
            """
            package com.example.at;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.util.EnumHand;
            import net.minecraft.world.World;
            public class SampleAtEntity extends Entity {
                public SampleAtEntity(World w) { super(w); }
                @Override protected void entityInit() {}
                @Override protected void readEntityFromNBT(net.minecraft.nbt.NBTTagCompound tag) {}
                @Override protected void writeEntityToNBT(net.minecraft.nbt.NBTTagCompound tag) {}
                private HelperHandler getHandler() { return new HelperHandler(); }
                public static class HelperHandler {
                    public boolean processInitialInteract(EntityPlayer p, EnumHand h) { return false; }
                }
                @Override
                public boolean processInitialInteract(EntityPlayer player, EnumHand hand) {
                    return getHandler().processInitialInteract(player, hand);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SampleCases.java"),
            """
            package com.example.at;
            import com.google.common.base.Optional;
            import com.google.common.base.Predicates;
            import com.mojang.authlib.GameProfile;
            import net.minecraft.block.BlockLog;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.entity.RenderManager;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.monster.EntityCreeper;
            import net.minecraft.network.datasync.DataParameter;
            import net.minecraft.util.EntitySelectors;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraftforge.common.config.Configuration;
            public class SampleCases {
                public Object pkt(NetworkContext ctx, Object msg) {
                    return ctx.getPacketFrom(msg);
                }
                public Object prof(GameProfile profile) {
                    return profile.getProperties().get("textures");
                }
                public void findAlive(World w, AxisAlignedBB box) {
                    w.getEntitiesWithinAABB(EntityLivingBase.class, box, Predicates.and(EntitySelectors.IS_ALIVE));
                }
                public void markUpdate(World w) {
                    w.markBlockRangeForRenderUpdate(0, 0, 0, 1, 1, 1);
                }
                public Object armorRend(Class<? extends ItemArmorCompat> cls) {
                    return CustomArmorRenderer.getRenderer(cls);
                }
                public void putRend(RenderManager rm) {
                    rm.entityRenderMap.put(EntityCreeper.class, null);
                }
                public void mobileSet(MobileChunk chunk, BlockPos pos, IBlockState state) {
                    chunk.setBlockState(pos, state);
                }
                public BlockLog.EnumAxis swapAxis(BlockLog.EnumAxis axis) {
                    net.minecraft.util.EnumFacing.Axis ref = net.minecraft.util.EnumFacing.Axis.X;
                    if (axis == BlockLog.EnumAxis.X) axis = BlockLog.EnumAxis.Z;
                    return axis;
                }
                public String blockKey(CustomBlock b) {
                    return b.getUnlocalizedName();
                }
                public Class<?> cfgClass(Configuration cfg) {
                    return Config.class;
                }
                public int mapDim(HeightMapData data) {
                    data.dimension = 1;
                    return data.dimension;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("OptionalTransformCase.java"),
            """
            package com.example.at;
            import com.google.common.base.Optional;
            public class OptionalTransformCase {
                public Optional<Integer> len(Optional<String> s) {
                    return s.transform(String::length);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val casesOut = Files.readString(src.resolve("SampleCases.java"))
        assertTrue("ctx.getPacketFrom(msg);" in casesOut, casesOut)
        assertTrue("toVanillaPacket" !in casesOut, casesOut)
        assertTrue("profile.getProperties().get(\"textures\");" in casesOut, casesOut)
        assertTrue("getValues()" !in casesOut, casesOut)
        assertTrue("Predicates.and(" !in casesOut, casesOut)
        assertTrue("CustomArmorRenderer.getRenderer(cls);" in casesOut, casesOut)
        assertTrue("getTileEntityRenderer(" !in casesOut, casesOut)
        assertTrue("putEntityRenderer(rm, CreeperEntity.class, null);" in casesOut, casesOut)
        assertTrue("chunk.setBlockState(pos, state);" in casesOut, casesOut)
        assertTrue("Direction.Axis.X" in casesOut && "Direction.Axis.Z" in casesOut, casesOut)
        assertTrue("b.getTranslationKey();" in casesOut, casesOut)
        assertTrue("return Config.class;" in casesOut, casesOut)
        assertTrue("ModporterLegacyConfiguration.Config.class" !in casesOut, casesOut)
        assertTrue("data.dimension = 1;" in casesOut, casesOut)
        assertTrue("return data.dimension;" in casesOut, casesOut)

        val entityOut = Files.readString(src.resolve("SampleAtEntity.java"))
        assertTrue("ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS" in entityOut, entityOut)

        val optOut = Files.readString(src.resolve("OptionalTransformCase.java"))
        assertTrue("import com.google.common.base.Optional;" in optOut, optOut)
        assertTrue("s.transform(String::length);" in optOut, optOut)

        val worldCompat = Files.readString(src.resolve("ModporterLegacyWorldCompat.java"))
        assertTrue("markBlockRangeForRenderUpdate(@Nullable Object target" in worldCompat, worldCompat)
    }

    @Test
    fun `batch 31AU binds sdkContext in ModsTomlAndBootstrapPass so IMCEvent does not leak unrelated catalog bridge packages`() {
        val sdkDir = Files.createDirectories(temp.resolve("sdk-au"))
        fun writeDummyJar(path: Path, entryName: String, content: ByteArray) {
            Files.createDirectories(path.parent)
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry(entryName))
                jos.write(content)
                jos.closeEntry()
            }
        }
        fun sha(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }

        val oldJar = sdkDir.resolve("old.jar")
        val newJar = sdkDir.resolve("new.jar")
        writeDummyJar(oldJar, "src-marker", "old".toByteArray())
        writeDummyJar(newJar, "dst-marker", "new".toByteArray())
        val sdkLock = sdkDir.resolve("sdk.json")
        val route = com.modporter.routes.MigrationRoutes.get("forge-1.12.2-to-forge-1.16.5")!!
        val ctx = com.modporter.routes.MigrationEngine.context(
            com.modporter.routes.MigrationRoutes.planner.plan(
                com.modporter.platforms.PlatformCoordinate("forge", "1.12.2"),
                com.modporter.platforms.PlatformCoordinate("forge", "1.16.5"),
            ),
            allowExperimental = true,
        )
        Files.writeString(
            sdkLock,
            """{"schema":"modporter.sdk-pair.v1","route":"${route.id}","source":{"path":"old.jar","sha256":"${sha(Files.readAllBytes(oldJar))}"},"target":{"path":"new.jar","sha256":"${sha(Files.readAllBytes(newJar))}"},"sourceClasspath":[],"targetClasspath":[]}""",
        )
        val sdkPair = requireNotNull(com.modporter.registry.SdkPair.resolve(sdkLock, ctx))

        // Compile a catalog jar with otherlib.ModporterLegacyWorldCompat exposed by otherlib.PublicApi
        val libSrc = Files.createDirectories(temp.resolve("otherlib-src/otherlib"))
        val libClasses = Files.createDirectories(temp.resolve("otherlib-classes"))
        val compatJava = libSrc.resolve("ModporterLegacyWorldCompat.java")
        val apiJava = libSrc.resolve("PublicApi.java")
        Files.writeString(compatJava, "package otherlib;\npublic class ModporterLegacyWorldCompat {}\n")
        Files.writeString(apiJava, "package otherlib;\npublic class PublicApi { public ModporterLegacyWorldCompat compat; }\n")
        val javac = requireNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        val rc = javac.run(null, null, null, "-d", libClasses.toString(), compatJava.toString(), apiJava.toString())
        assertEquals(0, rc, "javac failed for synthetic catalog jar")

        val catalogRoot = Files.createDirectories(temp.resolve("catalog-au"))
        val libJar = catalogRoot.resolve("repo/otherlib/otherlib/1.0.0/otherlib-1.0.0.jar")
        Files.createDirectories(libJar.parent)
        java.util.jar.JarOutputStream(Files.newOutputStream(libJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/mods.toml"))
            jos.write("""modId = "otherlib"""".toByteArray())
            jos.closeEntry()
            for (cls in listOf("otherlib/ModporterLegacyWorldCompat.class", "otherlib/PublicApi.class")) {
                jos.putNextEntry(java.util.jar.JarEntry(cls))
                jos.write(Files.readAllBytes(libClasses.resolve(cls)))
                jos.closeEntry()
            }
        }
        val receiptPath = temp.resolve("runs/otherlib/verify-receipt.json")
        Files.createDirectories(receiptPath.parent)
        val receiptBytes = """{"verified":true}""".toByteArray()
        Files.write(receiptPath, receiptBytes)
        val manifest = catalogRoot.resolve("port-catalog.json")
        Files.writeString(
            manifest,
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "otherlib:otherlib",
                  "targetPlatform": "forge@1.16.5",
                  "coordinate": "otherlib:otherlib:1.0.0",
                  "repository": "repo",
                  "sha256": "${sha(Files.readAllBytes(libJar))}",
                  "upstreamUrl": "https://example.invalid/otherlib",
                  "sourceRevision": "0123456789abcdef0123456789abcdef01234567",
                  "license": "MIT",
                  "packagePrefixes": ["otherlib."],
                  "validationReceipt": "../runs/otherlib/verify-receipt.json",
                  "validationReceiptSha256": "${sha(receiptBytes)}"
                }
              ]
            }
            """.trimIndent(),
        )
        val catalog = com.modporter.dependencies.PortCandidateCatalog.load(manifest)
        val sdkContext = Forge1122SdkContext(sdkPair, catalog)

        // Unbound SdkContext must not expose unrelated catalog bridge packages or modIds
        assertTrue(sdkContext.catalogBridgePackages.isEmpty(), sdkContext.catalogBridgePackages.toString())
        assertTrue(sdkContext.activeRuntimeModIds.isEmpty(), sdkContext.activeRuntimeModIds.toString())

        // Project that already has rewritten Forge 1.16.5 build.gradle WITHOUT otherlib dependency
        val modDir = Files.createDirectories(temp.resolve("mod-au"))
        val src = Files.createDirectories(modDir.resolve("src/main/java/com/example/au"))
        Files.writeString(
            modDir.resolve("build.gradle"),
            """
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            group = 'com.example.au'
            version = '1.0.0'
            archivesBaseName = 'aumod'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("AuMod.java"),
            """
            package com.example.au;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.Mod.EventHandler;
            import net.minecraftforge.fml.common.event.FMLInterModComms;
            @Mod(modid = "aumod", version = "1.0.0")
            public class AuMod {
                @EventHandler
                public void onImc(FMLInterModComms.IMCEvent evt) {}
            }
            """.trimIndent(),
        )

        val result = Forge1122To1165ModsTomlAndBootstrapPass(sdkContext).apply(modDir)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val modOut = Files.readString(src.resolve("AuMod.java"))
        assertTrue("com.example.au.ModporterLegacyWorldCompat.FMLInterModComms.IMCEvent.fromEvent(modporterEvt)" in modOut, modOut)
        assertFalse("otherlib.ModporterLegacyWorldCompat" in modOut, modOut)
    }

    @Test
    fun `batch 31AV preserves Entity and MultiPartEntityPart processInitialInteract returns while wrapping non-Entity helpers and rewrites MapData subclass dimension writes`() {
        val tempDir = Files.createDirectories(temp.resolve("b31av"))
        val src = Files.createDirectories(tempDir.resolve("src/main/java/com/example/av"))
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"avmod","name":"AV Mod","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("AvMod.java"),
            """
            package com.example.av;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "avmod", version = "1.0.0")
            public class AvMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomBoss.java"),
            """
            package com.example.av;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.util.EnumHand;
            import net.minecraft.world.World;
            public abstract class CustomBoss extends EntityLivingBase {
                public CustomBoss(World w) { super(w); }
                @Override
                public boolean processInitialInteract(EntityPlayer player, EnumHand hand) {
                    return super.processInitialInteract(player, hand);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomPart.java"),
            """
            package com.example.av;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.entity.MultiPartEntityPart;
            import net.minecraft.entity.IEntityMultiPart;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.util.EnumHand;
            public class CustomPart extends MultiPartEntityPart {
                private CustomBoss boss;
                public CustomPart(IEntityMultiPart p, String n, float w, float h) { super(p, n, w, h); }
                public CustomBoss getParent() { return (CustomBoss) this.parent; }
                @Override
                public boolean processInitialInteract(EntityPlayer player, EnumHand hand) {
                    if (player.isSneaking()) {
                        return ((EntityLivingBase) this.parent).processInitialInteract(player, hand);
                    }
                    if (player.isWet()) {
                        return this.boss.processInitialInteract(player, hand);
                    }
                    return this.getParent().processInitialInteract(player, hand);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("DummyPartEntity.java"),
            """
            package com.example.av;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.MultiPartEntityPart;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.util.EnumHand;
            import net.minecraft.world.World;
            public class DummyPartEntity extends Entity {
                private MultiPartEntityPart parent;
                public DummyPartEntity(World w) { super(w); }
                @Override protected void entityInit() {}
                @Override protected void readEntityFromNBT(NBTTagCompound tag) {}
                @Override protected void writeEntityToNBT(NBTTagCompound tag) {}
                @Override
                public boolean processInitialInteract(EntityPlayer player, EnumHand hand) {
                    return this.parent.processInitialInteract(player, hand);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("HelperWrapEntity.java"),
            """
            package com.example.av;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.util.EnumHand;
            import net.minecraft.world.World;
            public class HelperWrapEntity extends Entity {
                public HelperWrapEntity(World w) { super(w); }
                @Override protected void entityInit() {}
                @Override protected void readEntityFromNBT(NBTTagCompound tag) {}
                @Override protected void writeEntityToNBT(NBTTagCompound tag) {}
                private HelperHandler getHandler() { return new HelperHandler(); }
                public static class HelperHandler {
                    public boolean processInitialInteract(EntityPlayer p, EnumHand h) { return false; }
                }
                @Override
                public boolean processInitialInteract(EntityPlayer player, EnumHand hand) {
                    return getHandler().processInitialInteract(player, hand);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("CustomMapData.java"),
            """
            package com.example.av;
            import net.minecraft.world.storage.MapData;
            public class CustomMapData extends MapData {
                public CustomMapData(String mapname) { super(mapname); }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("PlainData.java"),
            """
            package com.example.av;
            public class PlainData {
                public int dimension;
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("MapWriter.java"),
            """
            package com.example.av;
            public class MapWriter {
                public void write(CustomMapData customData, PlainData plain) {
                    customData.dimension = 0;
                    plain.dimension = 1;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val partOut = Files.readString(src.resolve("CustomPart.java"))
        assertTrue("return ((LivingEntity) this.parent).processInitialInteract(player, hand);" in partOut, partOut)
        assertTrue("return this.boss.processInitialInteract(player, hand);" in partOut, partOut)
        assertTrue("return this.getParent().processInitialInteract(player, hand);" in partOut, partOut)
        assertFalse("ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS" in partOut, partOut)

        val dummyOut = Files.readString(src.resolve("DummyPartEntity.java"))
        assertTrue("return this.parent.processInitialInteract(player, hand);" in dummyOut, dummyOut)
        assertFalse("ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS" in dummyOut, dummyOut)

        val helperOut = Files.readString(src.resolve("HelperWrapEntity.java"))
        assertTrue("ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS" in helperOut, helperOut)

        val mapWriterOut = Files.readString(src.resolve("MapWriter.java"))
        assertTrue("ModporterLegacyWorldCompat.noopSetDimension(customData, 0);" in mapWriterOut, mapWriterOut)
        assertTrue("plain.dimension = 1;" in mapWriterOut, mapWriterOut)

        val worldCompat = Files.readString(src.resolve("ModporterLegacyWorldCompat.java"))
        assertTrue("((net.minecraft.world.storage.MapData) target).dimension = dimensionKey(dim);" in worldCompat, worldCompat)
        val mapping = worldCompat.substringAfter("dimensionKey(int dim) {").substringBefore("}")
        assertTrue("if (dim == 0) return World.OVERWORLD;" in mapping, mapping)
        assertTrue("if (dim == 1) return World.THE_END;" in mapping, mapping)
        assertTrue("if (dim == -1) return World.THE_NETHER;" in mapping, mapping)
        assertTrue("throw new UnsupportedOperationException" in mapping, mapping)
        assertTrue("No legacy ID for world key" in worldCompat)
        assertFalse("modporter_dim" in worldCompat)
    }

    @Test
    fun `batch 31AW preserves foreign StateContainer constructors and propagates Guava Optional retention to project callers`() {
        val tempDir = Files.createDirectories(temp.resolve("b31aw"))
        val src = Files.createDirectories(tempDir.resolve("src/main/java/com/example/aw"))
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"awmod","name":"AW Mod","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("AwMod.java"),
            """
            package com.example.aw;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "awmod", version = "1.0.0")
            public class AwMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("SyncEntity.java"),
            """
            package com.example.aw;
            import com.google.common.base.Optional;
            import net.minecraft.entity.Entity;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.network.datasync.DataParameter;
            import net.minecraft.network.datasync.DataSerializers;
            import net.minecraft.network.datasync.EntityDataManager;
            import net.minecraft.world.World;
            public class SyncEntity extends Entity {
                private static final DataParameter<Optional<String>> KEY = EntityDataManager.createKey(SyncEntity.class, DataSerializers.OPTIONAL_UNIQUE_ID);
                public SyncEntity(World w) { super(w); }
                @Override protected void entityInit() {}
                @Override protected void readEntityFromNBT(NBTTagCompound tag) {}
                @Override protected void writeEntityToNBT(NBTTagCompound tag) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("ForeignStateHolder.java"),
            """
            package com.example.aw;
            import com.example.lib.StateContainer;
            public class ForeignStateHolder {
                private final StateContainer container = new StateContainer("prop");
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("VanillaBlock.java"),
            """
            package com.example.aw;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.state.BlockStateContainer;
            public class VanillaBlock extends Block {
                public VanillaBlock() { super(Material.ROCK); }
                @Override protected BlockStateContainer createBlockState() {
                    return new BlockStateContainer(this);
                }
                public Object makeContainer() {
                    return new BlockStateContainer(this);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("GuavaProducer.java"),
            """
            package com.example.aw;
            import com.google.common.base.Optional;
            public class GuavaProducer {
                private Optional<String> cover = Optional.absent();
                public Optional<String> peek() {
                    return cover.transform(x -> x);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("GuavaConsumer.java"),
            """
            package com.example.aw;
            import com.google.common.base.Optional;
            public class GuavaConsumer {
                public Optional<String> read(GuavaProducer producer) {
                    final Optional<String> s = producer.peek();
                    return s;
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val syncOut = Files.readString(src.resolve("SyncEntity.java"))
        assertTrue("import java.util.Optional;" in syncOut, syncOut)

        val foreignOut = Files.readString(src.resolve("ForeignStateHolder.java"))
        assertTrue("new StateContainer(\"prop\")" in foreignOut, foreignOut)
        assertFalse("createStateContainer(" in foreignOut, foreignOut)

        val vanillaOut = Files.readString(src.resolve("VanillaBlock.java"))
        assertTrue("ModporterLegacyWorldCompat.createStateContainer(this)" in vanillaOut, vanillaOut)

        val prodOut = Files.readString(src.resolve("GuavaProducer.java"))
        assertTrue("import com.google.common.base.Optional;" in prodOut, prodOut)

        val consOut = Files.readString(src.resolve("GuavaConsumer.java"))
        assertTrue("import com.google.common.base.Optional;" in consOut, consOut)
        assertFalse("import java.util.Optional;" in consOut, consOut)
    }

    @Test
    fun `batch 31AX defers ItemStack-backed EVENT_BUS registrations in preInit until FMLCommonSetupEvent enqueueWork`() {
        val tempDir = Files.createDirectories(temp.resolve("b31ax"))
        val src = Files.createDirectories(tempDir.resolve("src/main/java/com/example/ax"))
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"axmod","name":"AX Mod","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("BucketHandler.java"),
            """
            package com.example.ax;
            import net.minecraft.item.ItemStack;
            public class BucketHandler {
                public BucketHandler(ItemStack stack) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("PlainHandler.java"),
            """
            package com.example.ax;
            public class PlainHandler {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("AxMod.java"),
            """
            package com.example.ax;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.Mod.EventHandler;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            @Mod(modid = "axmod", version = "1.0.0")
            public class AxMod {
                public static Item myBucket;
                @EventHandler
                public void preInit(FMLPreInitializationEvent evt) {
                    MinecraftForge.EVENT_BUS.register(new BucketHandler(new ItemStack(myBucket)));
                    MinecraftForge.EVENT_BUS.register(new PlainHandler());
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val modOut = Files.readString(src.resolve("AxMod.java"))
        assertTrue(
            "com.example.ax.ModporterModBusRegistrations.runWhenRegistriesReady(() -> MinecraftForge.EVENT_BUS.register(new BucketHandler(new ItemStack(myBucket))));" in modOut,
            modOut,
        )
        assertTrue("MinecraftForge.EVENT_BUS.register(new PlainHandler());" in modOut, modOut)
        assertFalse("runWhenRegistriesReady(() -> MinecraftForge.EVENT_BUS.register(new PlainHandler()))" in modOut, modOut)

        val regOut = Files.readString(src.resolve("ModporterModBusRegistrations.java"))
        assertTrue("public static void runWhenRegistriesReady(Runnable task)" in regOut, regOut)
        assertTrue("event.enqueueWork(() -> {" in regOut, regOut)
    }

    @Test
    fun `batch 31AY rewrites inline WorldVertexBufferUploader draw directly to static WorldVertexBufferUploader draw without double finishDrawing`() {
        val tempDir = Files.createDirectories(temp.resolve("b31ay"))
        val src = Files.createDirectories(tempDir.resolve("src/main/java/com/example/ay"))
        Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(
            tempDir.resolve("src/main/resources/mcmod.info"),
            """[{"modid":"aymod","name":"AY Mod","version":"1.0.0"}]""",
        )
        Files.writeString(
            src.resolve("AyMod.java"),
            """
            package com.example.ay;
            import net.minecraftforge.fml.common.Mod;
            @Mod(modid = "aymod", version = "1.0.0")
            public class AyMod {}
            """.trimIndent(),
        )
        Files.writeString(
            src.resolve("InlineDrawRenderer.java"),
            """
            package com.example.ay;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.WorldVertexBufferUploader;
            public class InlineDrawRenderer {
                public void flush(BufferBuilder vb) {
                    vb.finishDrawing();
                    new WorldVertexBufferUploader().draw(vb);
                }
            }
            """.trimIndent(),
        )

        assertTrue(Forge1122To1165ModsTomlAndBootstrapPass(null).apply(tempDir).errors.isEmpty())
        val apiPass = Forge1122To1165TypedApiPass(null).apply(tempDir)
        assertTrue(apiPass.errors.isEmpty(), apiPass.errors.joinToString())

        val out = Files.readString(src.resolve("InlineDrawRenderer.java"))
        assertTrue("net.minecraft.client.renderer.WorldVertexBufferUploader.draw(vb);" in out, out)
        assertFalse("ModporterLegacyLwjgl.drawBuffer(" in out, out)
    }
}

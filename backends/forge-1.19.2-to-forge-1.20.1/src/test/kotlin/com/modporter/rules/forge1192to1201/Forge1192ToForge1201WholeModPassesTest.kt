package com.modporter.rules.forge1192to1201

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1192ToForge1201WholeModPassesTest {
    @Test fun `migrates scoped loot, models and embedded weather commands once`(@TempDir root: Path) {
        fun asset(name: String, text: String): Path = root.resolve("src/main/resources/$name").apply {
            parent.createDirectories()
            writeText(text)
        }
        val loot = asset("data/demo/loot_tables/a.json",
            """{"conditions":[{"condition":"minecraft:alternative","terms":[]}],"type":"minecraft:alternatives"}""")
        val model = asset("assets/demo/models/item/b.json",
            """{"loader":"forge:separate-perspective","base":{"parent":"demo:block/b"},"perspectives":{}}""")
        val other = asset("assets/demo/lang/en_us.json", """{"condition":"minecraft:alternative","terms":[]}""")
        asset("optional/pack.mcmeta", """{"pack":{"pack_format":10,"description":"optional"}}""")
        val func = asset("optional/data/demo/functions/day.mcfunction",
            "# weather rain 0\r\nweather clear 0\r\nweather thunder 5\r\nweather rain 3s\r\n")
        val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
        assertEquals(4, pass.analyze(root).changes.size)
        assertTrue("weather clear 0" in func.readText())
        assertEquals(4, pass.apply(root).changes.size)
        assertTrue("minecraft:any_of" in loot.readText() && "minecraft:alternatives" in loot.readText())
        assertTrue("forge:separate_transforms" in model.readText() && "demo:block/b" in model.readText())
        assertTrue("minecraft:alternative" in other.readText())
        assertEquals("# weather rain 0\r\nweather clear\r\nweather thunder 5s\r\nweather rain 3s\r\n", func.readText())
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @TempDir lateinit var temp: Path

    @Test fun `mapping tables load cleanly with verified 1_19_2 to 1_20_1 entries`() {
        val m = Forge1192ToForge1201Mappings.INSTANCE
        assertEquals("org.joml.Vector3f", m.mapClassName("com.mojang.math.Vector3f"))
        assertEquals("net.minecraft.world.level.material.MapColor", m.mapClassName("net.minecraft.world.level.material.MaterialColor"))
        assertTrue(m.srg1201Fields.isNotEmpty() || m.srg1201Methods.isNotEmpty())
    }

    @Test fun `migrates gradle, resources, entity level, materials, tabs, joml, guiGraphics, damageSources, soundEvent, and registries`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = temp.resolve("samplemod").createDirectories()

        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories {
                    maven { url = 'https://files.minecraftforge.net/maven' }
                    maven { url = 'https://dvs1.progwml6.com/files/maven/' }
                }
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+', changing: true
                    classpath 'org.spongepowered:mixingradle:0.7.+'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply from: 'https://raw.githubusercontent.com/SizableShrimp/Forge-Class-Remapper/main/classremapper.gradle'
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)
            minecraft {
                mappings channel: 'parchment', version: '2022.11.27-1.19.2'
                accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.5.0'
            }
            def reobfFile = file("${'$'}buildDir/reobfJar/output.jar")
            task signJar(type: SignJar, dependsOn: jar) {
                keyStore = project.findProperty('keyStore')
            }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.19.2\nforge_version=43.5.0\nmapping_channel=parchment\nmapping_version=2022.11.27-1.19.2\n")
        val resDir = modDir.resolve("src/main/resources").createDirectories()
        resDir.resolve("META-INF").createDirectories().resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            [[mods]]
            modId="samplemod"
            version="1.0.0"
            [[dependencies.samplemod]]
                modId="forge"
                mandatory=true
                versionRange="[43,)"
            [[dependencies.samplemod]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.19.2,1.20)"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack": {"description": "Sample", "pack_format": 9, "forge:data_pack_format": 10}}""")
        resDir.resolve("data/samplemod/recipes").createDirectories().resolve("upgrade.json").writeText(
            """{"type": "minecraft:smithing", "base": {"item": "minecraft:diamond_sword"}, "addition": {"item": "minecraft:netherite_ingot"}, "result": {"item": "minecraft:netherite_sword"}}"""
        )
        resDir.resolve("samplemod.mixins.json").writeText(
            """{"required": true, "package": "com.example.samplemod.mixin", "compatibilityLevel": "JAVA_17", "mixins": ["ClientHudMixin"]}"""
        )

        val pkgDir = modDir.resolve("src/main/java/com/example/samplemod").createDirectories()
        modDir.resolve("src/main/java/com/example/samplemod/mixin").createDirectories().resolve("ClientHudMixin.java").writeText(
            """
            package com.example.samplemod.mixin;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Matrix4f;
            import net.minecraft.client.gui.Gui;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Gui.class)
            public class ClientHudMixin {
                Gui gui;
                @Inject(method = "renderHud(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/math/Matrix4f;)V", at = @At("TAIL"))
                private void onRender(PoseStack ps, Matrix4f mat, CallbackInfo ci) {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleMod.java").writeText(
            """
            package com.example.samplemod;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Vector3f;
            import net.minecraft.client.gui.GuiComponent;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.core.Registry;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.Material;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;

            @Mod("samplemod")
            public class SampleMod {
                public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "samplemod");
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "samplemod");
                public static final RegistryObject<Block> BLOCK = BLOCKS.register("test", () -> new Block(BlockBehaviour.Properties.of(Material.STONE)));
                public static final RegistryObject<Item> ITEM = ITEMS.register("test", () -> new BlockItem(BLOCK.get(), new Item.Properties().tab(CreativeModeTab.TAB_BUILDING_BLOCKS)));

                public SampleMod() {
                    var modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
                    BLOCKS.register(modEventBus);
                    ITEMS.register(modEventBus);
                }

                public static SoundEvent makeSound() {
                    return new SoundEvent(new ResourceLocation("samplemod", "ping"));
                }

                public void tick(Entity e, BlockEntity be, BlockState state, DamageSource ds) {
                    if (!e.level.isClientSide()) {
                        e.hurt(DamageSource.GENERIC, 2.0f);
                    }
                    Level beLevel = be.level;
                    boolean liq = state.getMaterial().isLiquid();
                    boolean bypass = ds.isBypassArmor();
                    var reg = Registry.ITEM;
                    var key = Registry.ITEM_REGISTRY;
                    var rot = Vector3f.YP.rotationDegrees(90.0f);
                }

                public static class MyScreen extends Screen {
                    @Override
                    public void render(PoseStack ps, int mx, int my, float pt) {
                        GuiComponent.fill(ps, 0, 0, 10, 10, 0xFFFFFFFF);
                        new Button(0, 0, 100, 20, Component.literal("OK"), b -> {});
                    }
                }
            }
            """.trimIndent()
        )

        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, "Migration errors: ${result.passResults.flatMap { it.errors }.joinToString()}")

        // Gradle & wrapper checks
        assertTrue(Files.isRegularFile(modDir.resolve("gradle/wrapper/gradle-wrapper.jar")))
        assertTrue("gradle-8.8-bin.zip" in modDir.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        val buildText = modDir.resolve("build.gradle").readText()
        assertTrue("1.20.1-47.4.0" in buildText, buildText)
        assertTrue("https://maven.minecraftforge.net/" in buildText)
        assertTrue("gradlePluginPortal()" in buildText)
        assertTrue("https://repo.spongepowered.org/repository/maven-public/" in buildText)
        assertFalse("classremapper.gradle" in buildText)
        assertTrue("jar.finalizedBy('reobfJar')" in buildText)
        assertTrue("https://maven.blamejared.com/" in buildText)
        assertTrue("// Missing accessTransformer file" in buildText)
        assertTrue("onlyIf { project.hasProperty('keyStore') }" in buildText)

        // Resource checks
        val toml = resDir.resolve("META-INF/mods.toml").readText()
        assertTrue("loaderVersion=\"[47,)\"" in toml)
        assertTrue("\"[1.20.1,1.21)\"" in toml)
        assertTrue("\"pack_format\": 15" in resDir.resolve("pack.mcmeta").readText())
        val recipe = resDir.resolve("data/samplemod/recipes/upgrade.json").readText()
        assertTrue("minecraft:smithing_transform" in recipe)
        assertTrue("\"template\"" in recipe)
        val mixinsJson = resDir.resolve("samplemod.mixins.json").readText()
        assertTrue("\"client\": [" in mixinsJson, mixinsJson)

        // AST checks
        val portedJava = pkgDir.resolve("SampleMod.java").readText()
        assertTrue("e.level().isClientSide()" in portedJava, portedJava)
        assertTrue("be.level;" in portedJava, portedJava)
        assertTrue("BlockBehaviour.Properties.of().mapColor(MapColor.STONE)" in portedJava, portedJava)
        assertTrue("state.liquid()" in portedJava, portedJava)
        assertFalse(".tab(" in portedJava, portedJava)
        assertTrue("BuildCreativeModeTabContentsEvent" in portedJava, portedJava)
        assertTrue("SoundEvent.createVariableRangeEvent(" in portedJava, portedJava)
        assertTrue("BuiltInRegistries.ITEM" in portedJava, portedJava)
        assertTrue("Registries.ITEM" in portedJava, portedJava)
        assertTrue("e.hurt(e.damageSources().generic()" in portedJava, portedJava)
        assertTrue("ds.is(DamageTypeTags.BYPASSES_ARMOR)" in portedJava, portedJava)
        assertTrue("Axis.YP.rotationDegrees(90.0f)" in portedJava, portedJava)
        assertTrue("render(GuiGraphics ps" in portedJava, portedJava)
        assertTrue("ps.fill(0, 0, 10, 10" in portedJava, portedJava)
        assertTrue("Button.builder(" in portedJava, portedJava)
        val portedMixin = modDir.resolve("src/main/java/com/example/samplemod/mixin/ClientHudMixin.java").readText()
        assertTrue("Lorg/joml/Matrix4f;" in portedMixin, portedMixin)
    }

    @Test fun `migrates wave2 entity, guiGraphics, container, itemStack, rendering, and creativeTab patterns universally`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk2"))
        val modDir = temp.resolve("wave2syn").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net/' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
            """.trimIndent()
        )
        val resDir = modDir.resolve("src/main/resources").createDirectories()
        resDir.resolve("META-INF").createDirectories().resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            [[mods]]
            modId="wave2syn"
            version="1.0.0"
            [[dependencies.wave2syn]]
                modId="forge"
                mandatory=true
                versionRange="[43,)"
            [[dependencies.wave2syn]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.19.2,1.20)"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack": {"description": "Syn", "pack_format": 9}}""")

        val pkgDir = modDir.resolve("src/main/java/com/example/wave2syn").createDirectories()
        pkgDir.resolve("Wave2Mod.java").writeText(
            """
            package com.example.wave2syn;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Quaternion;
            import java.util.function.Supplier;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.client.gui.components.EditBox;
            import net.minecraft.client.gui.components.Widget;
            import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
            import net.minecraft.client.renderer.block.model.ItemTransforms;
            import net.minecraft.client.renderer.entity.ItemRenderer;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Registry;
            import net.minecraft.network.protocol.Packet;
            import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.damagesource.IndirectEntityDamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.inventory.MenuType;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.level.Level;
            import net.minecraftforge.items.CapabilityItemHandler;
            import net.minecraftforge.network.IContainerFactory;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;

            @Mod("wave2syn")
            public class Wave2Mod {
                public static final class Items {
                    private static final DeferredRegister<Item> R = DeferredRegister.create(ForgeRegistries.ITEMS, "wave2syn");
                    public static final RegistryObject<Item> ONE, TWO, MAT;
                    static {
                        MAT = R.register("mat", () -> new Item(new Item.Properties().tab(CreativeModeTab.TAB_MATERIALS)));
                        final Supplier<Item> shared = () -> new Item(new Item.Properties().tab(CreativeModeTab.TAB_TRANSPORTATION));
                        ONE = R.register("one", shared);
                        TWO = R.register("two", shared);
                    }
                }
                public Wave2Mod() {
                    var modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
                    Items.R.register(modEventBus);
                }
                public static class MyCrafting extends CraftingContainer {
                    public MyCrafting() { super(null, 0, 0); }
                }
                public static abstract class MyEntity extends Entity {
                    public MyEntity() { super(null, null); this.maxUpStep = 1.2F; this.onGround = true; }
                    @Override public Packet<?> getAddEntityPacket() { return null; }
                    @Override public void positionRider(Entity p) { super.positionRider(p); }
                    public void sync(ServerPlayer sp, DamageSource ds, SynchedEntityData data, Entity other) {
                        ServerLevel sl = sp.getLevel();
                        if (other.isOnGround() && ds instanceof IndirectEntityDamageSource) {
                            new ClientboundSetEntityDataPacket(1, data, false);
                        }
                        new BlockPos(other.getX(), other.getY() - 0.5D, other.getZ());
                    }
                }
                public static abstract class MyScreen extends AbstractContainerScreen<Object> {
                    private static final ResourceLocation TEX = new ResourceLocation("wave2syn", "tex");
                    @Override public void render(PoseStack ps, int mx, int my, float pt) {
                        ps.pushPose();
                        helperPose(ps);
                        ps.popPose();
                        RenderSystem.disableTexture();
                        drawBar(ps);
                        this.renderTooltip(ps, mx, my);
                    }
                    @Override protected void renderBg(PoseStack ps, float pt, int mx, int my) {
                        RenderSystem.setShaderTexture(0, TEX);
                        this.blit(ps, 1, 2, 0, 0, 10, 10);
                        this.font.draw(ps, "hi", 1.0F, 2.0F, 0);
                        this.font.drawShadow(ps, "sh", 1, 2, 0);
                    }
                    private void drawBar(PoseStack ps) { this.fillGradient(ps, 0, 0, 5, 5, 1, 2); }
                    private void helperPose(PoseStack ps) { ps.pushPose(); }
                    public void scroll(AbstractWidget w, EditBox box) {
                        w.y += 16;
                        int y0 = w.y;
                        box.setFocus(true);
                        for (Widget wg : this.renderables) {}
                    }
                }
                public void misc(Recipe<?> rec, Level lvl, ItemStack s1, ItemStack s2, IContainerFactory<?> fac, TextureAtlasSprite sprite, ItemRenderer ir) {
                    Registry.register(null, null, null);
                    rec.assemble(null);
                    boolean same = s1.sameItem(s2) && ItemStack.tagMatches(s1, s2);
                    new MenuType<>(fac);
                    var cap = CapabilityItemHandler.ITEM_HANDLER_CAPABILITY;
                    var q = new Quaternion(0, -90, 0, true);
                    int w = sprite.getWidth();
                    var loc = sprite.atlas().location();
                    new HumanoidArmorLayer<>(null, null, null);
                    ir.renderStatic(s1, ItemTransforms.TransformType.FIXED, 0, 0, new PoseStack(), null, 0);
                }
            }
            """.trimIndent()
        )

        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, "Migration errors: ${result.passResults.flatMap { it.errors }.joinToString()}")

        val ported = pkgDir.resolve("Wave2Mod.java").readText()
        assertTrue("event.getTabKey() == CreativeModeTabs.INGREDIENTS" in ported && "event.accept(Items.MAT);" in ported, ported)
        assertTrue("event.accept(Items.ONE);" in ported && "event.accept(Items.TWO);" in ported, ported)
        assertFalse("TAB_MATERIALS" in ported, ported)
        assertFalse("event.accept(shared)" in ported, ported)
        assertTrue("extends TransientCraftingContainer" in ported, ported)
        assertTrue("this.setMaxUpStep(1.2F)" in ported, ported)
        assertTrue("this.setOnGround(true)" in ported, ported)
        assertTrue("Packet<ClientGamePacketListener> getAddEntityPacket()" in ported, ported)
        assertTrue("void positionRider(Entity p, Entity.MoveFunction moveFunction)" in ported, ported)
        assertTrue("super.positionRider(p, moveFunction)" in ported, ported)
        assertTrue("sp.serverLevel()" in ported, ported)
        assertTrue("other.onGround()" in ported, ported)
        assertTrue("ds.isIndirect()" in ported, ported)
        assertTrue("Objects.requireNonNullElse(data.packDirty(), List.of())" in ported, ported)
        assertTrue("BlockPos.containing(" in ported, ported)
        assertTrue("ps.pose().pushPose()" in ported && "helperPose(ps.pose())" in ported, ported)
        assertFalse("RenderSystem.disableTexture" in ported, ported)
        assertTrue("drawBar(GuiGraphics ps)" in ported, ported)
        assertTrue("this.renderTooltip(ps, mx, my)" in ported, ported)
        assertTrue("ps.blit(TEX, 1, 2, 0, 0, 10, 10)" in ported, ported)
        assertTrue("ps.drawString(this.font, \"hi\", 1.0F, 2.0F, 0, false)" in ported, ported)
        assertTrue("ps.drawString(this.font, \"sh\", 1, 2, 0, true)" in ported, ported)
        assertTrue("w.setY(" in ported && "w.getY()" in ported, ported)
        assertTrue("box.setFocused(true)" in ported, ported)
        assertTrue("Renderable wg" in ported, ported)
        assertTrue("import net.minecraft.core.Registry;" in ported, ported)
        assertTrue("rec.assemble(null, lvl.registryAccess())" in ported, ported)
        assertTrue("ItemStack.isSameItem(s1, s2)" in ported && "areCapsCompatible(s2)" in ported, ported)
        assertTrue("IForgeMenuType.create(fac)" in ported, ported)
        assertTrue("ForgeCapabilities.ITEM_HANDLER" in ported, ported)
        assertTrue("new Quaternionf().rotationXYZ((float) Math.toRadians(0)" in ported, ported)
        assertTrue("sprite.contents().width()" in ported && "sprite.atlasLocation()" in ported, ported)
        assertTrue("Minecraft.getInstance().getModelManager()" in ported, ported)
        assertTrue("ItemDisplayContext.FIXED, 0, 0, new PoseStack(), null, null, 0" in ported, ported)
    }

    @Test fun `migrates wave3 gradle ordering, cross-class guiGraphics, loot, recipes, armor, data providers, vector3f, and custom tabs`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk3"))
        val modDir = temp.resolve("wave3syn").createDirectories()

        modDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
            }
            repositories {
                mavenCentral()
            }
            minecraft {
                mappings channel: 'official', version: '1.19.2'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.1.16'
            }
            def gv = 'git log -1 --format=%h'.execute().in.text.trim()
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText(
            """
            version_minecraft=1.19.2
            version_forge_minecraft=1.19.2-43.1.16
            """.trimIndent()
        )
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            license="MIT"
            [[mods]]
            modId="wave3syn"
            version="1.0.0"
            displayName="Wave3Syn"
            [[dependencies.wave3syn]]
            modId="forge"
            mandatory=true
            versionRange="[43,)"
            ordering="NONE"
            side="BOTH"
            [[dependencies.wave3syn]]
            modId="minecraft"
            mandatory=true
            versionRange="[1.19.2,1.20)"
            ordering="NONE"
            side="BOTH"
            """.trimIndent()
        )

        val pkgDir = modDir.resolve("src/main/java/com/example/wave3syn").createDirectories()
        pkgDir.resolve("HelperGhost.java").writeText(
            """
            package com.example.wave3syn;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.gui.GuiComponent;
            public class HelperGhost {
                public void drawGhost(PoseStack ps) {
                    GuiComponent.fill(ps, 0, 0, 10, 10, 0);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("StandaloneBlockItem.java").writeText(
            """
            package com.example.wave3syn;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            import java.util.Collection;
            import java.util.Collections;
            public class StandaloneBlockItem extends BlockItem {
                public StandaloneBlockItem(Block b, Properties p) { super(b, p); }
                @Override
                public Collection<CreativeModeTab> getCreativeTabs() { return Collections.emptyList(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("WildcardArmor.java").writeText(
            """
            package com.example.wave3syn;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.*;
            public class WildcardArmor extends ArmorItem {
                public WildcardArmor(ArmorMaterial m, EquipmentSlot slot, Properties p) { super(m, slot, p); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("Wave3Mod.java").writeText(
            """
            package com.example.wave3syn;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Quaternion;
            import com.mojang.math.Vector3f;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.GuiComponent;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.renderer.entity.ItemRenderer;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.util.Mth;
            import net.minecraft.world.Container;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.animal.Cat;
            import net.minecraft.world.entity.animal.MushroomCow;
            import net.minecraft.world.entity.animal.Rabbit;
            import net.minecraft.world.entity.animal.horse.Llama;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.inventory.RecipeHolder;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.DoorBlock;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.storage.loot.LootContext;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
            import net.minecraft.world.phys.Vec3;
            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.client.gui.narration.NarrationElementOutput;
            import net.minecraft.client.renderer.texture.TextureAtlas;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraftforge.client.event.RenderGuiOverlayEvent;
            import net.minecraftforge.client.model.generators.BlockModelProvider;
            import net.minecraftforge.common.data.ExistingFileHelper;
            import net.minecraftforge.fml.common.Mod;
            import java.util.ArrayList;
            import java.util.Collection;
            import java.util.Collections;
            import java.util.List;
            import java.util.Random;

            @Mod("wave3syn")
            public class Wave3Mod {
                public static final CreativeModeTab TAB = new CreativeModeTab("wave3tab") {
                    @Override public ItemStack makeIcon() { return null; }
                };
                public Wave3Mod() {}
                public static class MyBlock extends Block {
                    public MyBlock(Properties p) { super(p); }
                    @Override public boolean isPossibleToRespawnInThis() { return false; }
                    @Override public boolean shouldCheckWeakPower(BlockState s, LevelReader w, net.minecraft.core.BlockPos p, net.minecraft.core.Direction d) { return false; }
                    @Override public List<ItemStack> getDrops(BlockState s, LootContext.Builder b) { return Collections.emptyList(); }
                }
                public static class MyBlockItem extends BlockItem {
                    public MyBlockItem(Block b, Properties p) { super(b, p.tab(TAB)); }
                    @Override public Collection<CreativeModeTab> getCreativeTabs() { return Collections.emptyList(); }
                }
                public static class MyArmor extends ArmorItem {
                    public MyArmor(Object m, EquipmentSlot slot, Properties p) { super(m, slot, p); }
                }
                public static class MyDirectArmor extends ArmorItem {
                    public MyDirectArmor(Object m, Properties p) { super(m, EquipmentSlot.HEAD, p); }
                }
                public static class MyModels extends BlockModelProvider {
                    public MyModels(DataGenerator gen, ExistingFileHelper efh) { super(gen, "wave3syn", efh); }
                }
                public static class MyDoor extends DoorBlock {
                    public MyDoor(Properties p) { super(p); }
                }
                public enum MyMat implements ArmorMaterial {
                    TIN;
                    public int getDurabilityForSlot(EquipmentSlot slot) { return slot.getIndex(); }
                    public int getDefenseForSlot(EquipmentSlot slot) { return slot.getIndex(); }
                }
                public static class MyWidget extends AbstractWidget {
                    @Override public void renderButton(PoseStack ps, int mx, int my, float pt) {
                        super.renderButton(ps, mx, my, pt);
                        int pos = x + y;
                    }
                    @Override public void updateNarration(NarrationElementOutput out) { super.updateNarration(out); }
                }
                public static abstract class MyRecipe<C extends Container> implements Recipe<C> {
                    @Override public ItemStack getResultItem() { return null; }
                    @Override public ItemStack assemble(C c) { return this.getResultItem(); }
                }
                public static abstract class MyScreen extends Screen {
                    private static final ResourceLocation BG = new ResourceLocation("wave3syn", "bg");
                    private final HelperGhost ghost = new HelperGhost();
                    @Override public void render(PoseStack ps, int mx, int my, float pt) {
                        RenderSystem.setShaderTexture(0, BG);
                        this.renderBg(ps);
                        this.renderItems(mx, my);
                        this.font.draw(ps, Component.literal("x"), 1, (float) my, 0);
                        this.renderTooltip(ps, Component.literal("tip"), mx, my);
                    }
                    private void renderBg(PoseStack ps) { this.ghost.drawGhost(ps); this.renderButton(ps, 0, 0); }
                    private void renderButton(PoseStack ps, int x, int y) { this.blit(ps, x, y, 0, 0, 10, 10); }
                    private void renderItems(int x, int y) { Minecraft.getInstance().getItemRenderer().renderAndDecorateFakeItem(null, x, y); }
                    public void onOverlay(RenderGuiOverlayEvent.Post evt, Font fr) {
                        PoseStack mxs = evt.getPoseStack();
                        fillGradient(mxs, 0, 0, 10, 10, 1, 2);
                        hLine(mxs, 0, 10, 0, 1);
                        vLine(mxs, 0, 0, 10, 1);
                        drawCenteredString(mxs, fr, Component.literal("a"), 0, 0, 1);
                    }
                }
                public void apis(ServerLevel sl, MinecraftServer srv, Recipe<?> rec, RecipeHolder holder, Player pl, ItemStack a, ItemStack b, Cat cat, Rabbit rab, MushroomCow mcow, Llama llama, Vec3 v, long delay, TextureAtlasSprite sp, ArrayList<MyRecipe<?>> list) {
                    LootContext.Builder lb = new LootContext.Builder(sl).withRandom(new Random());
                    srv.getLootTables().get(null).getRandomItems(lb.create(LootContextParamSets.FISHING));
                    rec.getResultItem();
                    holder.awardUsedRecipes(pl);
                    boolean same = ItemStack.isSame(a, b) && a.sameItemStackIgnoreDurability(b);
                    Object cv = cat.getCatVariant();
                    int rt = rab.getRabbitType();
                    Object mt = mcow.getMushroomType();
                    int lt = llama.getVariant();
                    pl.flyingSpeed = 0.05F;
                    long clamped = Mth.clamp(delay, 500, 5000);
                    CraftingContainer cc = new CraftingContainer(null, 3, 3);
                    TextureAtlas atlas = sp.atlas();
                    ResourceLocation al = atlas.location();
                    list.forEach(r -> { r.getResultItem(); });
                    Vector3f vf = new Vector3f(v);
                    vf.transform(new Quaternion(0, 1, 0, 0));
                }
            }
            """.trimIndent()
        )

        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, "Migration errors: ${result.passResults.flatMap { it.errors }.joinToString()}")

        val buildGradle = modDir.resolve("build.gradle").readText()
        assertTrue(buildGradle.indexOf("maven.minecraftforge.net") in 0 until buildGradle.indexOf("mavenCentral()"), buildGradle)
        assertTrue("def gv = '0000000'" in buildGradle, buildGradle)
        val props = modDir.resolve("gradle.properties").readText()
        assertTrue("version_forge_minecraft=1.20.1-47.4.0" in props, props)

        val helperPorted = pkgDir.resolve("HelperGhost.java").readText()
        assertTrue("public void drawGhost(GuiGraphics ps)" in helperPorted, helperPorted)
        assertTrue("ps.fill(0, 0, 10, 10, 0)" in helperPorted, helperPorted)

        val ported = pkgDir.resolve("Wave3Mod.java").readText()
        assertTrue("CreativeModeTab.builder().title(Component.translatable(\"itemGroup.wave3tab\")).icon(() -> null).build()" in ported, ported)
        assertTrue("event.register(net.minecraft.core.registries.Registries.CREATIVE_MODE_TAB" in ported, ported)
        assertTrue("isPossibleToRespawnInThis(BlockState state)" in ported, ported)
        assertTrue("shouldCheckWeakPower(BlockState s, SignalGetter w" in ported, ported)
        assertTrue("getDrops(BlockState s, LootParams.Builder b)" in ported, ported)
        assertTrue("super(b, p);" in ported && "@Override" !in ported.substringAfter("class MyBlockItem").substringBefore("class MyArmor"), ported)
        assertTrue("case HEAD ->" in ported && "ArmorItem.Type.HELMET;" in ported, ported)
        assertTrue("super(m, ArmorItem.Type.HEAD" !in ported && "ArmorItem.Type.HEAD" !in ported && "ArmorItem.Type.HELMET" in ported, ported)
        assertTrue("super(gen.getPackOutput(), \"wave3syn\", efh);" in ported, ported)
        assertTrue("getResultItem(RegistryAccess registryAccess)" in ported, ported)
        assertTrue("assemble(C c, RegistryAccess registryAccess)" in ported, ported)
        assertTrue("this.getResultItem(registryAccess)" in ported, ported)
        assertTrue("private void renderBg(GuiGraphics ps)" in ported, ported)
        assertTrue("private void renderButton(GuiGraphics ps, int x, int y)" in ported, ported)
        assertFalse("renderWidget" in ported.substringAfter("class MyScreen").substringBefore("public void apis"), ported)
        assertTrue("ps.blit(BG, x, y, 0, 0, 10, 10)" in ported, ported)
        assertTrue("(int) ((float) my)" in ported, ported)
        assertTrue("ps.renderTooltip(this.font, Component.literal(\"tip\"), mx, my)" in ported, ported)
        assertTrue("renderItems(GuiGraphics " in ported && "renderFakeItem(null, x, y)" in ported, ported)
        assertTrue("GuiGraphics mxs = evt.getGuiGraphics();" in ported, ported)
        assertTrue("mxs.fillGradient(" in ported && "mxs.hLine(" in ported && "mxs.vLine(" in ported && "mxs.drawCenteredString(" in ported, ported)
        assertTrue("new LootParams.Builder(sl)" in ported, ported)
        assertTrue("srv.getLootData().getLootTable(null)" in ported, ported)
        assertTrue("rec.getResultItem(sl.registryAccess())" in ported, ported)
        assertTrue("holder.awardUsedRecipes(pl, Collections.emptyList())" in ported, ported)
        assertTrue("ItemStack.isSameItem(a, b)" in ported, ported)
        assertTrue("cat.getVariant()" in ported, ported)
        assertTrue("v.toVector3f()" in ported, ported)
        assertTrue("vf.rotate(" in ported, ported)
        assertTrue("super(p, BlockSetType.OAK);" in ported, ported)
        assertTrue("getDurabilityForType(ArmorItem.Type slot)" in ported && "slot.getSlot().getIndex()" in ported, ported)
        assertTrue("public void renderWidget(GuiGraphics ps" in ported && "super.renderButton" !in ported, ported)
        assertTrue("this.getX() + this.getY()" in ported && "updateWidgetNarration" in ported, ported)
        assertTrue("new LootParams.Builder(sl)" in ported && ".withRandom" !in ported, ported)
        assertTrue("rab.getVariant().id()" in ported && "mcow.getVariant()" in ported && "llama.getVariant().getId()" in ported, ported)
        assertTrue("pl.getAbilities().setFlyingSpeed(0.05F)" in ported, ported)
        assertTrue("Math.max((long)" in ported, ported)
        assertTrue("new TransientCraftingContainer(null, 3, 3)" in ported, ported)
        assertTrue("sp.atlasLocation()" in ported && "atlas.location()" !in ported, ported)
        assertTrue("r.getResultItem(" in ported, ported)
        val standalone = pkgDir.resolve("StandaloneBlockItem.java").readText()
        assertFalse("@Override" in standalone, standalone)
        val wildcardArmor = pkgDir.resolve("WildcardArmor.java").readText()
        assertTrue("ArmorItem.Type.HELMET" in wildcardArmor, wildcardArmor)
    }

    @Test fun `migrates Wave 5A gradle AP-only staging, versioned mods_toml ids, and universal GeckoLib 3 to 4 APIs`() {
        val sdkDir = temp.resolve("sdk-w5a").createDirectories()
        val srcJar = compileStubJar(
            sdkDir.resolve("src-1.19.2"),
            sdkDir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
                "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
                "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { HEAD, CHEST, LEGS, FEET }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties {} }",
                "net/minecraft/world/item/ArmorMaterial.java" to "package net.minecraft.world.item; public interface ArmorMaterial { int getDefenseForSlot(net.minecraft.world.entity.EquipmentSlot s); int getDurabilityForSlot(net.minecraft.world.entity.EquipmentSlot s); }",
                "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem extends Item { protected final net.minecraft.world.entity.EquipmentSlot slot = null; public ArmorItem(ArmorMaterial m, net.minecraft.world.entity.EquipmentSlot s, Properties p){} }",
                "net/minecraft/world/level/material/Material.java" to "package net.minecraft.world.level.material; public class Material { public static final Material PLANT = new Material(); public static final Material REPLACEABLE_PLANT = new Material(); public static final Material VEGETABLE = new Material(); }",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState { public net.minecraft.world.level.material.Material getMaterial(){ return null; } }",
                "net/minecraft/commands/arguments/EntitySummonArgument.java" to "package net.minecraft.commands.arguments; public class EntitySummonArgument { public static EntitySummonArgument id(){ return null; } public static Object getSummonableEntity(Object c, String n){ return null; } }",
                "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent { public static final Object CODEC = new Object(); }",
                "net/minecraft/client/renderer/entity/ItemRenderer.java" to "package net.minecraft.client.renderer.entity; public class ItemRenderer { public void renderAndDecorateItem(Object s, int x, int y){} public void renderGuiItemDecorations(Object f, Object s, int x, int y){} }",
                "net/minecraft/data/loot/ChestLoot.java" to "package net.minecraft.data.loot; public class ChestLoot { public void accept(java.util.function.BiConsumer<Object, Object> c){} }",
                "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
                "net/minecraft/world/damagesource/IndirectEntityDamageSource.java" to "package net.minecraft.world.damagesource; public class IndirectEntityDamageSource extends DamageSource { public IndirectEntityDamageSource(String m, Object d, Object c){} }",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
                "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; public class HumanoidModel<T> { public Object head; }",
                "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
                "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
                "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
                "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType {}",
                "net/minecraftforge/client/extensions/common/IClientItemExtensions.java" to "package net.minecraftforge.client.extensions.common; public interface IClientItemExtensions {}",
            ),
        )
        val dstJar = compileStubJar(
            sdkDir.resolve("dst-1.20.1"),
            sdkDir.resolve("forge-1.20.1.jar"),
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
                "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
                "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { HEAD, CHEST, LEGS, FEET }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties {} }",
                "net/minecraft/world/item/ArmorMaterial.java" to "package net.minecraft.world.item; public interface ArmorMaterial { int getDefenseForType(ArmorItem.Type t); int getDurabilityForType(ArmorItem.Type t); }",
                "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem extends Item { public enum Type { HELMET, CHESTPLATE, LEGGINGS, BOOTS; public net.minecraft.world.entity.EquipmentSlot getSlot(){ return null; } } public Type getType(){ return null; } public ArmorItem(ArmorMaterial m, Type t, Properties p){} }",
                "net/minecraft/tags/BlockTags.java" to "package net.minecraft.tags; public class BlockTags { public static final Object SWORD_EFFICIENT = new Object(); public static final Object REPLACEABLE = new Object(); }",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState { public boolean is(Object tag){ return false; } public boolean canBeReplaced(){ return false; } }",
                "net/minecraft/commands/arguments/ResourceLocationArgument.java" to "package net.minecraft.commands.arguments; public class ResourceLocationArgument { public static ResourceLocationArgument id(){ return null; } public static Object getId(Object c, String n){ return null; } }",
                "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent { public static final Object CODEC = new Object(); public static final Object DIRECT_CODEC = new Object(); }",
                "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics { public com.mojang.blaze3d.vertex.PoseStack pose(){ return null; } public void renderItem(Object s, int x, int y){} public void renderItemDecorations(Object f, Object s, int x, int y){} }",
                "net/minecraft/client/renderer/entity/ItemRenderer.java" to "package net.minecraft.client.renderer.entity; public class ItemRenderer {}",
                "net/minecraft/data/loot/LootTableSubProvider.java" to "package net.minecraft.data.loot; public interface LootTableSubProvider { void generate(java.util.function.BiConsumer<Object, Object> c); }",
                "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { static <T> Holder<T> direct(T v){ return null; } }",
                "net/minecraft/world/damagesource/DamageType.java" to "package net.minecraft.world.damagesource; public class DamageType { public DamageType(String m, float e){} }",
                "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource { public DamageSource(net.minecraft.core.Holder<DamageType> h, Object d, Object c){} }",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
                "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; public class HumanoidModel<T> { public Object head; }",
                "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
                "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
                "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
                "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType {}",
                "net/minecraftforge/client/extensions/common/IClientItemExtensions.java" to "package net.minecraftforge.client.extensions.common; public interface IClientItemExtensions {}",
            ),
        )
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )

        // Synthetic catalog with GeckoLib 4 + AP-only library + runtime Forge library
        val catDir = temp.resolve("cat-w5a").createDirectories()
        val geckoJarRel = "repo/software/bernie/geckolib/geckolib-forge-1.20.1/4.4.9/geckolib-forge-1.20.1-4.4.9.jar"
        val geckoJar = catDir.resolve(geckoJarRel)
        geckoJar.parent.createDirectories()
        compileStubJar(
            catDir.resolve("gecko-src"),
            geckoJar,
            mapOf(
                "software/bernie/geckolib/core/animatable/GeoAnimatable.java" to "package software.bernie.geckolib.core.animatable; public interface GeoAnimatable {}",
                "software/bernie/geckolib/animatable/GeoEntity.java" to "package software.bernie.geckolib.animatable; public interface GeoEntity extends software.bernie.geckolib.core.animatable.GeoAnimatable {}",
                "software/bernie/geckolib/animatable/GeoItem.java" to "package software.bernie.geckolib.animatable; public interface GeoItem extends software.bernie.geckolib.core.animatable.GeoAnimatable {}",
                "software/bernie/geckolib/renderer/GeoEntityRenderer.java" to "package software.bernie.geckolib.renderer; public class GeoEntityRenderer<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> { public Object getTextureLocation(Object e){ return null; } }",
            ),
        )
        // Add META-INF/mods.toml to geckoJar
        val geckoJarWithToml = catDir.resolve(geckoJarRel + ".tmp")
        java.util.zip.ZipFile(geckoJar.toFile()).use { zf ->
            JarOutputStream(Files.newOutputStream(geckoJarWithToml)).use { out ->
                zf.entries().asSequence().forEach { e ->
                    out.putNextEntry(JarEntry(e.name))
                    zf.getInputStream(e).use { it.copyTo(out) }
                    out.closeEntry()
                }
                out.putNextEntry(JarEntry("META-INF/mods.toml"))
                out.write("[[mods]]\nmodId=\"geckolib\"\nversion=\"4.4.9\"\n".toByteArray())
                out.closeEntry()
            }
        }
        Files.move(geckoJarWithToml, geckoJar, java.nio.file.StandardCopyOption.REPLACE_EXISTING)

        val apJar = catDir.resolve("repo/io/example/helper-common/0.3.5/helper-common-0.3.5.jar")
        apJar.parent.createDirectories()
        JarOutputStream(Files.newOutputStream(apJar)).use { out ->
            out.putNextEntry(JarEntry("META-INF/services/javax.annotation.processing.Processor"))
            out.write("io.example.ApProcessor\n".toByteArray())
            out.closeEntry()
        }
        val rtJar = catDir.resolve("repo/io/example/helper-forge/0.3.5/helper-forge-0.3.5.jar")
        rtJar.parent.createDirectories()
        JarOutputStream(Files.newOutputStream(rtJar)).use { out ->
            out.putNextEntry(JarEntry("META-INF/mods.toml"))
            out.write("[[mods]]\nmodId=\"helper\"\nversion=\"0.3.5\"\n".toByteArray())
            out.closeEntry()
        }

        val receiptsDir = catDir.resolve("receipts").createDirectories()
        fun writeRec(name: String, coord: String, jar: Path): String {
            val r = receiptsDir.resolve(name)
            r.writeText("""{"schemaVersion":1,"artifact":"$coord","jarSha256":"${sha256(jar)}"}""")
            return sha256(r)
        }
        val gRec = writeRec("gecko.json", "software.bernie.geckolib:geckolib-forge-1.20.1:4.4.9", geckoJar)
        val apRec = writeRec("ap.json", "io.example:helper-common:0.3.5", apJar)
        val rtRec = writeRec("rt.json", "io.example:helper-forge:0.3.5", rtJar)
        val catFile = catDir.resolve("catalog.json")
        catFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "software.bernie.geckolib:geckolib-forge-1.19",
                  "targetPlatform": "forge@1.20.1",
                  "coordinate": "software.bernie.geckolib:geckolib-forge-1.20.1:4.4.9",
                  "repository": "repo",
                  "sha256": "${sha256(geckoJar)}",
                  "upstreamUrl": "https://example.invalid/gecko",
                  "sourceRevision": "${sha256(geckoJar)}",
                  "license": "MIT",
                  "packagePrefixes": ["software.bernie.geckolib."],
                  "validationReceipt": "receipts/gecko.json",
                  "validationReceiptSha256": "$gRec",
                  "producer": "ModPorter",
                  "transitive": false
                },
                {
                  "sourceModule": "io.example:helper-common",
                  "targetPlatform": "forge@1.20.1",
                  "coordinate": "io.example:helper-common:0.3.5",
                  "repository": "repo",
                  "sha256": "${sha256(apJar)}",
                  "upstreamUrl": "https://example.invalid/ap",
                  "sourceRevision": "${sha256(apJar)}",
                  "license": "MIT",
                  "packagePrefixes": ["io.example.helper."],
                  "validationReceipt": "receipts/ap.json",
                  "validationReceiptSha256": "$apRec",
                  "producer": "ModPorter",
                  "transitive": false
                },
                {
                  "sourceModule": "io.example:helper-forge",
                  "targetPlatform": "forge@1.20.1",
                  "coordinate": "io.example:helper-forge:0.3.5",
                  "repository": "repo",
                  "sha256": "${sha256(rtJar)}",
                  "upstreamUrl": "https://example.invalid/rt",
                  "sourceRevision": "${sha256(rtJar)}",
                  "license": "MIT",
                  "packagePrefixes": ["io.example.helper.forge."],
                  "validationReceipt": "receipts/rt.json",
                  "validationReceiptSha256": "$rtRec",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent(),
        )

        val modDir = temp.resolve("w5a-mod").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            apply from: 'https://raw.githubusercontent.com/SizableShrimp/ForgeUpdatesRemapper/main/remapper.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.2.8'
                implementation fg.deobf("software.bernie.geckolib:geckolib-forge-1.19:3.1.39")
                compileOnly(annotationProcessor("io.example:helper-common:0.3.5"))
                implementation(jarJar("io.example:helper-forge:0.3.5")) {
                    jarJar.ranged(it, "[0.3.5,)")
                }
                runtimeOnly fg.deobf("other_unused:other_unused:1.0.0")
            }
            """.trimIndent(),
        )
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText(
            """
            loaderVersion="[43,)"
            [[mods]]
            modId="samplegecko"
            version="1.0.0"
            [[dependencies.samplegecko]]
                modId="geckolib3"
                mandatory=true
                versionRange="[3.1.38,)"
                ordering="NONE"
                side="BOTH"
            """.trimIndent(),
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/gecko").createDirectories()
        pkgDir.resolve("SampleArmor.java").writeText(
            """
            package com.example.gecko;
            import software.bernie.geckolib3.core.IAnimatable;
            import software.bernie.geckolib3.core.PlayState;
            import software.bernie.geckolib3.core.builder.AnimationBuilder;
            import software.bernie.geckolib3.core.builder.ILoopType.EDefaultLoopTypes;
            import software.bernie.geckolib3.core.controller.AnimationController;
            import software.bernie.geckolib3.core.event.predicate.AnimationEvent;
            import software.bernie.geckolib3.core.manager.AnimationData;
            import software.bernie.geckolib3.core.manager.AnimationFactory;
            import software.bernie.geckolib3.item.GeoArmorItem;
            import software.bernie.geckolib3.util.GeckoLibUtil;
            import static software.bernie.geckolib3.core.builder.ILoopType.EDefaultLoopTypes.LOOP;
            public class SampleArmor extends GeoArmorItem implements IAnimatable {
                private final AnimationFactory factory = new AnimationFactory(this);
                public SampleArmor(net.minecraft.world.item.ArmorMaterial mat, net.minecraft.world.entity.EquipmentSlot slot, Properties props) {
                    super(mat, slot, props);
                    int d = mat.getDefenseForSlot(this.slot);
                    int dur = mat.getDurabilityForSlot(this.slot);
                }
                @Override public void registerControllers(AnimationData data) {
                    data.addAnimationController(new AnimationController<>(this, "c", 0, this::pred));
                }
                @Override public AnimationFactory getFactory() { return this.factory; }
                private <P extends IAnimatable> PlayState pred(AnimationEvent<P> event) {
                    event.getController().setAnimation(new AnimationBuilder().addAnimation("idle", true));
                    event.getController().setAnimation(new AnimationBuilder().addAnimation("once", EDefaultLoopTypes.PLAY_ONCE));
                    event.getController().setAnimation(new AnimationBuilder().addAnimation("spin", LOOP));
                    return PlayState.CONTINUE;
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleArmorRenderer.java").writeText(
            """
            package com.example.gecko;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import software.bernie.geckolib3.geo.render.built.GeoBone;
            import software.bernie.geckolib3.geo.render.built.GeoCube;
            import software.bernie.geckolib3.renderers.geo.GeoArmorRenderer;
            import software.bernie.geckolib3.util.GeoUtils;
            import software.bernie.geckolib3.util.RenderUtils;
            public class SampleArmorRenderer extends GeoArmorRenderer<SampleArmor> {
                @Override public void renderRecursively(GeoBone bone, PoseStack poseStack, VertexConsumer buffer, int packedLight, int packedOverlay, float r, float g, float b, float a) {
                    RenderUtils.translate(bone, poseStack);
                    GeoUtils.copyRotations(this.head, bone);
                    renderCubesOfBone(bone, poseStack, buffer, packedLight, packedOverlay, r, g, b, a);
                    renderChildBones(bone, poseStack, buffer, packedLight, packedOverlay, r, g, b, a);
                }
                @Override public void renderCubesOfBone(GeoBone bone, PoseStack poseStack, VertexConsumer buffer, int packedLight, int packedOverlay, float r, float g, float b, float a) {
                    for (GeoCube cube : bone.childCubes) {
                        if (!bone.cubesAreHidden()) {
                            Object x = this.currentArmorItem;
                            Object y = entityLiving;
                            renderCube(cube, poseStack, buffer, packedLight, packedOverlay, r, g, b, a);
                        }
                    }
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleModel.java").writeText(
            """
            package com.example.gecko;
            import net.minecraft.resources.ResourceLocation;
            import software.bernie.geckolib3.core.event.predicate.AnimationEvent;
            import software.bernie.geckolib3.core.molang.MolangParser;
            import software.bernie.geckolib3.core.processor.IBone;
            import software.bernie.geckolib3.model.AnimatedGeoModel;
            import software.bernie.geckolib3.model.provider.data.EntityModelData;
            import software.bernie.geckolib3.resource.GeckoLibCache;
            public class SampleModel extends AnimatedGeoModel<SampleArmor> {
                @Override public ResourceLocation getModelResource(SampleArmor o) { return null; }
                @Override public ResourceLocation getTextureResource(SampleArmor o) { return null; }
                @Override public ResourceLocation getAnimationResource(SampleArmor o) { return null; }
                @Override public void setLivingAnimations(SampleArmor e, Integer id, AnimationEvent ev) {
                    super.setLivingAnimations(e, id, ev);
                    IBone b = this.getAnimationProcessor().getBone("head");
                    EntityModelData ed = (EntityModelData) ev.getExtraDataOfType(EntityModelData.class).get(0);
                    float y = ed.netHeadYaw;
                    MolangParser p = GeckoLibCache.getInstance().parser;
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleClientInit.java").writeText(
            """
            package com.example.gecko;
            import software.bernie.geckolib3.renderers.geo.GeoArmorRenderer;
            public class SampleClientInit {
                public static void register() {
                    GeoArmorRenderer.registerArmorRenderer(SampleArmor.class, SampleArmorRenderer::new);
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleMatTool.java").writeText(
            """
            package com.example.gecko;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.Material;
            public class SampleMatTool {
                public float speed(BlockState state) {
                    Material material = state.getMaterial();
                    return material != Material.PLANT && material != Material.REPLACEABLE_PLANT && material != Material.VEGETABLE ? 1.0F : 1.5F;
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleGeoMixin.java").writeText(
            """
            package com.example.gecko;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            import software.bernie.geckolib3.core.IAnimatable;
            import software.bernie.geckolib3.renderers.geo.GeoEntityRenderer;
            @Mixin(GeoEntityRenderer.class)
            public abstract class SampleGeoMixin<T extends LivingEntity & IAnimatable> {
                @Inject(method = "Lsoftware/bernie/geckolib3/renderers/geo/GeoEntityRenderer;getTextureLocation(Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/resources/ResourceLocation;", at = @At("RETURN"), cancellable = true, remap = false)
                private void bindTex(T instance, CallbackInfoReturnable<ResourceLocation> cir) {}
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleCmd.java").writeText(
            """
            package com.example.gecko;
            import net.minecraft.commands.arguments.EntitySummonArgument;
            public class SampleCmd {
                public Object arg() { return EntitySummonArgument.id(); }
                public Object read(Object c) { return EntitySummonArgument.getSummonableEntity(c, "e"); }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleSoundCodecAndHud.java").writeText(
            """
            package com.example.gecko;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.entity.ItemRenderer;
            import net.minecraft.sounds.SoundEvent;
            public class SampleSoundCodecAndHud {
                public static final Object S_CODEC = SoundEvent.CODEC;
                private static void renderSlot(PoseStack ps, ItemRenderer itemRenderer, Object stack, Object font, int x, int y) {
                    ps.pushPose();
                    itemRenderer.renderAndDecorateItem(stack, x, y);
                    ps.popPose();
                    itemRenderer.renderGuiItemDecorations(font, stack, x, y);
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleChestLootAndDamage.java").writeText(
            """
            package com.example.gecko;
            import java.util.function.BiConsumer;
            import net.minecraft.data.loot.ChestLoot;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.damagesource.IndirectEntityDamageSource;
            public class SampleChestLootAndDamage extends ChestLoot {
                @Override public void accept(BiConsumer<Object, Object> c) {}
                public DamageSource make(Object a, Object b) { return new IndirectEntityDamageSource("x", a, b); }
                public DamageSource cast(DamageSource src) {
                    IndirectEntityDamageSource ds = (IndirectEntityDamageSource) src;
                    return ds;
                }
            }
            """.trimIndent(),
        )

        val catalog = com.modporter.dependencies.PortCandidateCatalog.load(catFile)
        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val report = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")

        val buildAfter = modDir.resolve("build.gradle").readText()
        assertFalse("remapper.gradle" in buildAfter, buildAfter)
        assertTrue("compileOnly files('libs-ap/helper-common-0.3.5.jar')" in buildAfter, buildAfter)
        assertTrue("annotationProcessor files('libs-ap/helper-common-0.3.5.jar')" in buildAfter, buildAfter)
        assertTrue("implementation files('libs/helper-forge-0.3.5.jar')" in buildAfter, buildAfter)
        assertTrue("// unreferenced 1.19.x dev dependency omitted:" in buildAfter && "other_unused" in buildAfter, buildAfter)
        assertTrue(Files.isRegularFile(modDir.resolve("libs-ap/helper-common-0.3.5.jar")))
        assertFalse(Files.isRegularFile(modDir.resolve("libs/helper-common-0.3.5.jar")))
        assertTrue(Files.isRegularFile(modDir.resolve("libs/helper-forge-0.3.5.jar")))

        val modsToml = metaInf.resolve("mods.toml").readText()
        assertTrue("modId=\"geckolib\"" in modsToml, modsToml)
        assertTrue("versionRange=\"[4.0,)\"" in modsToml, modsToml)

        val armor = pkgDir.resolve("SampleArmor.java").readText()
        assertFalse("software.bernie.geckolib3" in armor, armor)
        assertTrue("extends ArmorItem implements GeoItem" in armor, armor)
        assertTrue("AnimatableInstanceCache" in armor && "GeckoLibUtil.createInstanceCache(this)" in armor, armor)
        assertTrue("registerControllers(AnimatableManager.ControllerRegistrar data)" in armor, armor)
        assertTrue("data.add(new AnimationController<>(" in armor, armor)
        assertTrue("getAnimatableInstanceCache()" in armor, armor)
        assertTrue("RawAnimation.begin().thenLoop(\"idle\")" in armor, armor)
        assertTrue("RawAnimation.begin().then(\"once\", Animation.LoopType.PLAY_ONCE)" in armor, armor)
        assertTrue("initializeClient(" in armor && "prepForRender(" in armor && "SampleArmorRenderer::new" in armor, armor)
        assertTrue("mat.getDefenseForType(this.getType())" in armor, armor)
        assertTrue("mat.getDurabilityForType(this.getType())" in armor, armor)
        assertTrue("super(mat, switch(slot)" in armor || "super(mat, switch (slot)" in armor, armor)

        val matTool = pkgDir.resolve("SampleMatTool.java").readText()
        assertFalse("net.minecraft.world.level.material.Material" in matTool, matTool)
        assertFalse("Material material" in matTool, matTool)
        assertTrue("BlockTags.SWORD_EFFICIENT" in matTool && "BlockTags.REPLACEABLE" in matTool, matTool)

        val geoMixin = pkgDir.resolve("SampleGeoMixin.java").readText()
        assertFalse("software.bernie.geckolib3" in geoMixin, geoMixin)
        assertTrue("getTextureLocation(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/resources/ResourceLocation;" in geoMixin, geoMixin)
        assertFalse("remap = false" in geoMixin, geoMixin)
        assertTrue("class SampleGeoMixin<T extends Entity & GeoAnimatable>" in geoMixin, geoMixin)

        val cmd = pkgDir.resolve("SampleCmd.java").readText()
        assertFalse("EntitySummonArgument" in cmd, cmd)
        assertTrue("import net.minecraft.commands.arguments.ResourceLocationArgument;" in cmd, cmd)
        assertTrue("ResourceLocationArgument.id()" in cmd, cmd)
        assertTrue("ResourceLocationArgument.getId(c, \"e\")" in cmd, cmd)

        val hud = pkgDir.resolve("SampleSoundCodecAndHud.java").readText()
        assertTrue("SoundEvent.DIRECT_CODEC" in hud, hud)
        assertTrue("renderSlot(GuiGraphics ps," in hud, hud)
        assertTrue("ps.pose().pushPose()" in hud && "ps.pose().popPose()" in hud, hud)
        assertTrue("ps.renderItem(stack, x, y)" in hud, hud)
        assertTrue("ps.renderItemDecorations(font, stack, x, y)" in hud, hud)

        val cld = pkgDir.resolve("SampleChestLootAndDamage.java").readText()
        assertFalse("extends ChestLoot" in cld, cld)
        assertFalse("import net.minecraft.data.loot.ChestLoot;" in cld, cld)
        assertTrue("implements LootTableSubProvider" in cld, cld)
        assertTrue("public void generate(BiConsumer<Object, Object> c)" in cld, cld)
        assertFalse("IndirectEntityDamageSource" in cld, cld)
        assertTrue("new DamageSource(Holder.direct(new DamageType(\"x\", 0.1F)), a, b)" in cld, cld)
        assertTrue("DamageSource ds = src;" in cld, cld)

        val renderer = pkgDir.resolve("SampleArmorRenderer.java").readText()
        assertFalse("software.bernie.geckolib3" in renderer, renderer)
        assertTrue("RenderUtils.translateMatrixToBone(poseStack, bone)" in renderer, renderer)
        assertTrue("RenderUtils.matchModelPartRot(this.head, bone)" in renderer, renderer)
        assertTrue("bone.getCubes()" in renderer && "bone.isHidingChildren()" in renderer, renderer)
        assertTrue("this.animatable" in renderer && "this.currentEntity" in renderer, renderer)
        assertTrue("renderCube(poseStack, cube," in renderer, renderer)
        assertTrue("MultiBufferSource bufferSource" in renderer, renderer)

        val model = pkgDir.resolve("SampleModel.java").readText()
        assertFalse("software.bernie.geckolib3" in model, model)
        assertTrue("extends GeoModel<SampleArmor>" in model, model)
        assertTrue("setCustomAnimations(SampleArmor e, long id, AnimationState<SampleArmor> ev)" in model, model)
        assertTrue("CoreGeoBone b" in model, model)
        assertTrue("ev.getData(DataTickets.ENTITY_MODEL_DATA)" in model, model)
        assertTrue("ed.netHeadYaw()" in model, model)
        assertTrue("MolangParser.INSTANCE" in model, model)

        val init = pkgDir.resolve("SampleClientInit.java").readText()
        assertFalse("registerArmorRenderer" in init, init)
        assertFalse("software.bernie.geckolib3" in init, init)
    }

    @Test
    fun `migrates Wave 5C pulled-up mixin, GeckoLib 4 extended and armor renderers, MC 1_20_1, and EnchantWithMob APIs`() {
        val temp = Files.createTempDirectory("modporter-w5c-test-")
        val srcJar = compileStubJar(
            temp.resolve("src-1192"),
            temp.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public boolean isDay(){ return true; } }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public net.minecraft.world.level.Level level; public boolean isOnGround(){ return false; } }",
                "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public float flyingSpeed; public void travel(net.minecraft.world.phys.Vec3 v){} public void setSpeed(float s){} }",
                "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity {}",
                "net/minecraft/world/entity/animal/Animal.java" to "package net.minecraft.world.entity.animal; public class Animal extends net.minecraft.world.entity.Mob {}",
                "net/minecraft/world/entity/animal/horse/AbstractHorse.java" to "package net.minecraft.world.entity.animal.horse; public class AbstractHorse extends net.minecraft.world.entity.animal.Animal { public void travel(net.minecraft.world.phys.Vec3 v){} public void tick(){} }",
                "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem { public Object getSlot(){ return null; } }",
                "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion { public Object getSourceMob(){ return null; } }",
                "net/minecraft/world/level/pathfinder/WalkNodeEvaluator.java" to "package net.minecraft.world.level.pathfinder; public class WalkNodeEvaluator { protected Object evaluateBlockPathType(Object a, boolean b, boolean c, Object d, Object e){ return e; } }",
                "net/minecraft/advancements/critereon/EntityPredicate.java" to "package net.minecraft.advancements.critereon; public class EntityPredicate { public static class Composite { public static Composite wrap(Object e){ return null; } public static Composite create(Object... c){ return null; } } }",
                "net/minecraft/world/entity/ai/behavior/RunIf.java" to "package net.minecraft.world.entity.ai.behavior; public class RunIf<E> { public RunIf(Object p, Object b){} }",
                "net/minecraft/world/entity/ai/behavior/BackUpIfTooClose.java" to "package net.minecraft.world.entity.ai.behavior; public class BackUpIfTooClose<E> { public BackUpIfTooClose(int d, float s){} }",
                "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public Object getPackOutput(){ return null; } }",
                "net/minecraft/data/tags/EntityTypeTagsProvider.java" to "package net.minecraft.data.tags; public class EntityTypeTagsProvider { public EntityTypeTagsProvider(Object p, String m, Object e){} protected void addTags(){} }",
                "net/minecraft/data/advancements/AdvancementProvider.java" to "package net.minecraft.data.advancements; public class AdvancementProvider { public AdvancementProvider(Object p, Object e){} protected void registerAdvancements(java.util.function.Consumer<Object> c, Object e){} }",
            ),
        )
        val dstJar = compileStubJar(
            temp.resolve("dst-1201"),
            temp.resolve("forge-1.20.1.jar"),
            mapOf(
                "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public boolean isDay(){ return true; } }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { private net.minecraft.world.level.Level level; public net.minecraft.world.level.Level level(){ return level; } public boolean onGround(){ return false; } }",
                "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public void travel(net.minecraft.world.phys.Vec3 v){} public void setSpeed(float s){} }",
                "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity {}",
                "net/minecraft/world/entity/animal/Animal.java" to "package net.minecraft.world.entity.animal; public class Animal extends net.minecraft.world.entity.Mob {}",
                "net/minecraft/world/entity/animal/horse/AbstractHorse.java" to "package net.minecraft.world.entity.animal.horse; public class AbstractHorse extends net.minecraft.world.entity.animal.Animal { public void tick(){} }",
                "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem { public Object getEquipmentSlot(){ return null; } }",
                "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion { public Object getIndirectSourceEntity(){ return null; } }",
                "net/minecraft/world/level/pathfinder/WalkNodeEvaluator.java" to "package net.minecraft.world.level.pathfinder; public class WalkNodeEvaluator { protected Object evaluateBlockPathType(Object a, Object b, Object c){ return c; } }",
                "net/minecraft/advancements/critereon/EntityPredicate.java" to "package net.minecraft.advancements.critereon; public class EntityPredicate { public static ContextAwarePredicate wrap(Object e){ return null; } }",
                "net/minecraft/advancements/critereon/ContextAwarePredicate.java" to "package net.minecraft.advancements.critereon; public class ContextAwarePredicate { public static ContextAwarePredicate create(Object... c){ return null; } }",
                "net/minecraft/world/entity/ai/behavior/declarative/BehaviorBuilder.java" to "package net.minecraft.world.entity.ai.behavior.declarative; public class BehaviorBuilder { public static Object triggerIf(Object p, Object b){ return null; } }",
                "net/minecraft/world/entity/ai/behavior/BackUpIfTooClose.java" to "package net.minecraft.world.entity.ai.behavior; public class BackUpIfTooClose { public static Object create(int d, float s){ return null; } }",
                "net/minecraft/world/entity/ai/behavior/BehaviorControl.java" to "package net.minecraft.world.entity.ai.behavior; public interface BehaviorControl<E> {}",
                "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public Object getPackOutput(){ return null; } }",
                "net/minecraft/data/tags/EntityTypeTagsProvider.java" to "package net.minecraft.data.tags; public class EntityTypeTagsProvider { public EntityTypeTagsProvider(Object p, Object l, String m, Object e){} protected void addTags(Object l){} }",
                "net/minecraftforge/common/data/BlockTagsProvider.java" to "package net.minecraftforge.common.data; public class BlockTagsProvider {}",
                "net/minecraft/data/advancements/AdvancementProvider.java" to "package net.minecraft.data.advancements; public class AdvancementProvider { public AdvancementProvider(Object p, Object l, java.util.List<Object> s){} }",
                "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { NONE }",
                "net/minecraftforge/network/simple/SimpleChannel.java" to "package net.minecraftforge.network.simple; public class SimpleChannel { public static class MessageBuilder { public MessageBuilder consumerMainThread(Object c){ return this; } } }",
            ),
        )
        val sdkLock = temp.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )

        val catDir = temp.resolve("w5c-cat").createDirectories()
        val geckoJar = catDir.resolve("repo/software/bernie/geckolib/geckolib-forge-1.20.1/4.4.9/geckolib-forge-1.20.1-4.4.9.jar")
        val ewmJar = catDir.resolve("repo/baguchan/enchantwithmob/enchantwithmob/1.20.1-11.0.1/enchantwithmob-1.20.1-11.0.1.jar")
        geckoJar.parent.createDirectories()
        ewmJar.parent.createDirectories()
        compileStubJar(
            catDir.resolve("gecko-src"),
            geckoJar,
            mapOf(
                "software/bernie/geckolib/core/animatable/GeoAnimatable.java" to "package software.bernie.geckolib.core.animatable; public interface GeoAnimatable {}",
                "software/bernie/geckolib/core/animatable/model/CoreGeoBone.java" to "package software.bernie.geckolib.core.animatable.model; public interface CoreGeoBone { float getPosX(); void setPosX(float x); }",
                "software/bernie/geckolib/model/GeoModel.java" to "package software.bernie.geckolib.model; public abstract class GeoModel<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> { public void applyMolangQueries(T a, double t){} }",
                "software/bernie/geckolib/renderer/GeoEntityRenderer.java" to "package software.bernie.geckolib.renderer; public class GeoEntityRenderer<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> { public Object addRenderLayer(Object l){ return this; } }",
                "software/bernie/geckolib/renderer/DynamicGeoEntityRenderer.java" to "package software.bernie.geckolib.renderer; public class DynamicGeoEntityRenderer<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> extends GeoEntityRenderer<T> {}",
                "software/bernie/geckolib/renderer/GeoArmorRenderer.java" to "package software.bernie.geckolib.renderer; public class GeoArmorRenderer<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> {}",
                "software/bernie/geckolib/renderer/layer/GeoRenderLayer.java" to "package software.bernie.geckolib.renderer.layer; public abstract class GeoRenderLayer<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> { public GeoRenderLayer(Object r){} }",
                "software/bernie/geckolib/core/object/Color.java" to "package software.bernie.geckolib.core.object; public class Color { public Color(int c){} }",
            ),
        )
        compileStubJar(
            catDir.resolve("ewm-src"),
            ewmJar,
            mapOf(
                "baguchan/enchantwithmob/api/IEnchantCap.java" to "package baguchan.enchantwithmob.api; public interface IEnchantCap { baguchan.enchantwithmob.capability.MobEnchantCapability getEnchantCap(); }",
                "baguchan/enchantwithmob/capability/MobEnchantCapability.java" to "package baguchan.enchantwithmob.capability; public class MobEnchantCapability {}",
                "baguchan/enchantwithmob/EnchantWithMob.java" to "package baguchan.enchantwithmob; public class EnchantWithMob {}",
                "baguchan/enchantwithmob/registry/MobEnchants.java" to "package baguchan.enchantwithmob.registry; public class MobEnchants { public static java.util.function.Supplier<Object> getRegistry(){ return null; } }",
            ),
        )
        val receiptsDir = catDir.resolve("receipts").createDirectories()
        val gRec = receiptsDir.resolve("gecko.json").also { it.writeText("""{"schemaVersion":1,"artifact":"g","jarSha256":"${sha256(geckoJar)}"}""") }
        val eRec = receiptsDir.resolve("ewm.json").also { it.writeText("""{"schemaVersion":1,"artifact":"e","jarSha256":"${sha256(ewmJar)}"}""") }
        val catFile = catDir.resolve("catalog.json")
        catFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "software.bernie.geckolib:geckolib-forge-1.19",
                  "targetPlatform": "forge@1.20.1",
                  "coordinate": "software.bernie.geckolib:geckolib-forge-1.20.1:4.4.9",
                  "repository": "repo",
                  "sha256": "${sha256(geckoJar)}",
                  "upstreamUrl": "https://example.invalid/gecko",
                  "sourceRevision": "${sha256(geckoJar)}",
                  "license": "MIT",
                  "packagePrefixes": ["software.bernie.geckolib."],
                  "validationReceipt": "receipts/gecko.json",
                  "validationReceiptSha256": "${sha256(gRec)}",
                  "producer": "ModPorter",
                  "transitive": false
                },
                {
                  "sourceModule": "baguchan.enchantwithmob:enchantwithmob",
                  "targetPlatform": "forge@1.20.1",
                  "coordinate": "baguchan.enchantwithmob:enchantwithmob:1.20.1-11.0.1",
                  "repository": "repo",
                  "sha256": "${sha256(ewmJar)}",
                  "upstreamUrl": "https://example.invalid/ewm",
                  "sourceRevision": "${sha256(ewmJar)}",
                  "license": "MIT",
                  "packagePrefixes": ["baguchan.enchantwithmob."],
                  "validationReceipt": "receipts/ewm.json",
                  "validationReceiptSha256": "${sha256(eRec)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent(),
        )

        val modDir = temp.resolve("w5c-mod").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.2.8'
                implementation fg.deobf("software.bernie.geckolib:geckolib-forge-1.19:3.1.39")
                implementation fg.deobf("baguchan.enchantwithmob:enchantwithmob:1.19.2-7.0.0")
            }
            """.trimIndent(),
        )
        modDir.resolve("src/main/resources/META-INF").createDirectories().resolve("mods.toml").writeText(
            "loaderVersion=\"[43,)\"\n[[mods]]\nmodId=\"samplew5c\"\nversion=\"1.0.0\"\n",
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/w5c").createDirectories()

        pkgDir.resolve("HorseTravelMixin.java").writeText(
            """
            package com.example.w5c;
            import net.minecraft.world.entity.animal.Animal;
            import net.minecraft.world.entity.animal.horse.AbstractHorse;
            import net.minecraft.world.phys.Vec3;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(AbstractHorse.class)
            public abstract class HorseTravelMixin extends Animal {
                @Inject(at = @At("HEAD"), method = "travel", cancellable = true)
                private void onTravel(Vec3 v, CallbackInfo ci) {
                    if (true) {
                        this.flyingSpeed = 0.02F;
                        super.travel(v);
                        ci.cancel();
                    }
                }
                @Inject(at = @At("HEAD"), method = "tick")
                private void onTick(CallbackInfo ci) {}
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleExtendedRenderer.java").writeText(
            """
            package com.example.w5c;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.block.model.ItemTransforms.TransformType;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.state.BlockState;
            import software.bernie.example.client.DefaultBipedBoneIdents;
            import software.bernie.geckolib3.geo.render.built.GeoBone;
            import software.bernie.geckolib3.item.GeoArmorItem;
            import software.bernie.geckolib3.renderers.geo.GeoArmorRenderer;
            import software.bernie.geckolib3.renderers.geo.ExtendedGeoEntityRenderer;
            import software.bernie.geckolib3.core.object.Color;
            public class SampleExtendedRenderer extends ExtendedGeoEntityRenderer<Object> {
                public SampleExtendedRenderer() { super(); }
                @Override protected void renderRecursively(GeoBone bone, PoseStack s, VertexConsumer vc, int l, int o, float r, float g, float b, float a) {
                    bone.setCubesHidden(true);
                    super.renderRecursively(bone, s, vc, l, o, r, g, b, a);
                }
                @Override protected ItemStack getHeldItemForBone(String name, Object e) {
                    if (name.equals(DefaultBipedBoneIdents.LEFT_HAND_BONE_IDENT)) return this.mainHand;
                    return null;
                }
                @Override protected BlockState getHeldBlockForBone(String name, Object e) { return null; }
                @Override protected void setLimbBoneVisible(GeoArmorRenderer<? extends GeoArmorItem> ar) {
                    ar.getGeoModelProvider().getBone("head");
                }
                @Override public Color getRenderColor(Object a, float pt, PoseStack s, Object buf, VertexConsumer vc, int l) {
                    return Color.ofTransparent(0xFFFFFF);
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleModelAndMisc.java").writeText(
            """
            package com.example.w5c;
            import baguchan.enchantwithmob.EnchantWithMob;
            import baguchan.enchantwithmob.capability.MobEnchantCapability;
            import baguchan.enchantwithmob.registry.MobEnchants;
            import net.minecraft.advancements.critereon.EntityPredicate;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.ai.behavior.BackUpIfTooClose;
            import net.minecraft.world.entity.ai.behavior.RunIf;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.level.Explosion;
            import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
            import net.minecraftforge.network.simple.SimpleChannel;
            import net.minecraftforge.registries.DeferredRegister;
            import software.bernie.geckolib3.core.IAnimatable;
            import software.bernie.geckolib3.core.processor.IBone;
            import software.bernie.geckolib3.model.AnimatedGeoModel;
            public class SampleModelAndMisc<T extends LivingEntity> extends AnimatedGeoModel<IAnimatable> {
                public T mob;
                public static final Object REG = DeferredRegister.create(MobEnchants.MOB_ENCHANT_REGISTRY, "sample");
                @Override public void setMolangQueries(IAnimatable a, double t) {
                    super.setMolangQueries(a, t);
                }
                public void bonePos(IBone b) {
                    b.setPositionX(b.getPositionX() + 1.0F);
                }
                public void misc(ArmorItem armor, Explosion exp, SimpleChannel ch, LivingEntity le) {
                    Object s = armor.getSlot();
                    Object m = exp.getSourceMob();
                    ch.messageBuilder().consumer(null);
                    Object p = EntityPredicate.Composite.wrap(null);
                    Object r = new RunIf<>(null, new BackUpIfTooClose<>(6, 0.75F));
                    Object k = MobEnchants.MOB_ENCHANT_REGISTRY.getKey(null);
                    MobEnchantCapability cap = le.getCapability(EnchantWithMob.MOB_ENCHANT_CAP).orElse(new MobEnchantCapability());
                    boolean hasDay = this.mob.level.isDay();
                }
                static class MyEval extends WalkNodeEvaluator {
                    @Override protected Object evaluateBlockPathType(Object a, boolean b, boolean c, Object d, Object e) {
                        return super.evaluateBlockPathType(a, b, c, d, e);
                    }
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleEntityTags.java").writeText(
            """
            package com.example.w5c;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.tags.EntityTypeTagsProvider;
            public class SampleEntityTags extends EntityTypeTagsProvider {
                public SampleEntityTags(DataGenerator g, Object efh) {
                    super(g.getPackOutput(), "samplew5c", efh);
                }
                @Override protected void addTags() {}
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleAdv.java").writeText(
            """
            package com.example.w5c;
            import java.util.function.Consumer;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.advancements.AdvancementProvider;
            public class SampleAdv extends AdvancementProvider {
                public SampleAdv(DataGenerator g, Object efh) {
                    super(g.getPackOutput(), efh);
                }
                @Override protected void registerAdvancements(Consumer<Object> c, Object efh) {}
            }
            """.trimIndent(),
        )

        val catalog = com.modporter.dependencies.PortCandidateCatalog.load(catFile)
        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val report = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")

        val mixin = pkgDir.resolve("HorseTravelMixin.java").readText()
        assertTrue("@Override\n    public void travel(Vec3 v)" in mixin || "public void travel(Vec3 v)" in mixin, mixin)
        assertTrue("this.setSpeed(0.02F);" in mixin, mixin)
        assertTrue("return;" in mixin && "ci.cancel();" !in mixin, mixin)
        assertTrue("super.travel(v);" in mixin, mixin)
        assertTrue("@Inject(at = @At(\"HEAD\"), method = \"tick\")" in mixin, mixin)

        val ext = pkgDir.resolve("SampleExtendedRenderer.java").readText()
        assertTrue("extends DynamicGeoEntityRenderer<Object>" in ext, ext)
        assertTrue("BlockAndItemGeoLayer" in ext && "SampleExtendedRenderer.this.getHeldItemForBone" in ext, ext)
        assertTrue("\"bipedHandLeft\"" in ext && "DefaultBipedBoneIdents" !in ext, ext)
        assertTrue("bone.setHidden(true);" in ext, ext)
        assertTrue("ArmorItem" in ext && "GeoArmorItem" !in ext, ext)
        assertTrue("new Color(0xFFFFFF)" in ext, ext)
        assertTrue("getRenderColor(Object a, float pt, int l)" in ext, ext)
        assertFalse("ItemTransforms.TransformType" in ext, ext)

        val misc = pkgDir.resolve("SampleModelAndMisc.java").readText()
        assertTrue("applyMolangQueries(" in misc, misc)
        assertTrue("b.setPosX(b.getPosX() + 1.0F);" in misc, misc)
        assertTrue("armor.getEquipmentSlot()" in misc, misc)
        assertTrue("exp.getIndirectSourceEntity()" in misc, misc)
        assertTrue("consumerMainThread(null)" in misc, misc)
        assertTrue("EntityPredicate.wrap(null)" in misc, misc)
        assertTrue("BehaviorBuilder.triggerIf(null, BackUpIfTooClose.create(6, 0.75F))" in misc, misc)
        assertTrue("MobEnchants.getRegistry().get().getKey(null)" in misc, misc)
        assertTrue("instanceof IEnchantCap" in misc, misc)
        assertTrue("this.mob.level().isDay()" in misc, misc)
        assertTrue("evaluateBlockPathType(Object a, Object d, Object e)" in misc, misc)

        val tags = pkgDir.resolve("SampleEntityTags.java").readText()
        assertTrue("lookupProvider" in tags && "addTags(HolderLookup.Provider" in tags, tags)

        val adv = pkgDir.resolve("SampleAdv.java").readText()
        assertTrue("AdvancementSubProvider" in adv && "registerAdvancements" !in adv, adv)
    }

    private fun buildSyntheticSdkLock(dir: Path): Path {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.19.2"),
            dir.resolve("forge-1.19.2.jar"),
            mapOf(
                "com/mojang/math/Vector3f.java" to "package com.mojang.math; public class Vector3f { public static final Vector3f YP = new Vector3f(); public Vector3f(){} public Vector3f(float x, float y, float z){} public Vector3f(net.minecraft.world.phys.Vec3 v){} public void transform(com.mojang.math.Quaternion q){} public void transform(com.mojang.math.Matrix3f m){} public Vector3f rotationDegrees(float d){ return this; } }",
                "com/mojang/math/Vector4f.java" to "package com.mojang.math; public class Vector4f { public Vector4f(float x, float y, float z, float w){} public void transform(com.mojang.math.Matrix4f m){} }",
                "com/mojang/math/Quaternion.java" to "package com.mojang.math; public class Quaternion { public Quaternion(float x, float y, float z, float w){} }",
                "com/mojang/math/Matrix3f.java" to "package com.mojang.math; public class Matrix3f {}",
                "com/mojang/math/Matrix4f.java" to "package com.mojang.math; public class Matrix4f {}",
                "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component literal(String s){ return null; } }",
                "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> { Registry<?> ITEM = null; Object ITEM_REGISTRY = null; Object LOOT_ITEM_REGISTRY = null; }",
                "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public BlockPos offset(double x, double y, double z){ return this; } }",
                "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { NORTH }",
                "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent { public SoundEvent(net.minecraft.resources.ResourceLocation r){} }",
                "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource { public static final DamageSource GENERIC = new DamageSource(); public static final DamageSource ON_FIRE = new DamageSource(); public static final DamageSource MAGIC = new DamageSource(); public static DamageSource mobAttack(net.minecraft.world.entity.LivingEntity e){ return GENERIC; } public static DamageSource playerAttack(net.minecraft.world.entity.player.Player p){ return GENERIC; } public boolean isBypassArmor(){ return false; } }",
                "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 {}",
                "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer { public net.minecraft.world.level.storage.loot.LootTables getLootTables(){ return null; } }",
                "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public boolean isClientSide(){ return false; } }",
                "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
                "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth { public static int clamp(int v, int lo, int hi){ return v; } public static float clamp(float v, float lo, float hi){ return v; } public static double atan2(double y, double x){ return 0; } }",
                "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { HEAD, CHEST, LEGS, FEET; public int getIndex(){ return 0; } }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public net.minecraft.world.level.Level level; public boolean hurt(net.minecraft.world.damagesource.DamageSource d, float a){ return true; } public boolean isOnGround(){ return false; } public net.minecraft.core.BlockPos blockPosition(){ return null; } public float getYRot(){ return 0f; } }",
                "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public float hurtDir; public void calculateEntityAnimation(LivingEntity e, boolean b){} }",
                "net/minecraft/world/entity/animal/Cat.java" to "package net.minecraft.world.entity.animal; public class Cat extends net.minecraft.world.entity.Entity { public Object getCatVariant(){ return null; } }",
                "net/minecraft/world/entity/animal/Rabbit.java" to "package net.minecraft.world.entity.animal; public class Rabbit extends net.minecraft.world.entity.Entity { public int getRabbitType(){ return 0; } }",
                "net/minecraft/world/entity/animal/MushroomCow.java" to "package net.minecraft.world.entity.animal; public class MushroomCow extends net.minecraft.world.entity.Entity { public Object getMushroomType(){ return null; } }",
                "net/minecraft/world/entity/animal/horse/Llama.java" to "package net.minecraft.world.entity.animal.horse; public class Llama extends net.minecraft.world.entity.Entity { public int getVariant(){ return 0; } public void setVariant(int v){} }",
                "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity { public float flyingSpeed; }",
                "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; public class ServerPlayer extends net.minecraft.world.entity.Entity { public Object getLevel(){ return null; } }",
                "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity { public net.minecraft.world.level.Level level; }",
                "net/minecraft/world/level/material/Material.java" to "package net.minecraft.world.level.material; public class Material { public static final Material STONE = new Material(); public boolean isLiquid(){ return false; } }",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState { public net.minecraft.world.level.material.Material getMaterial(){ return null; } }",
                "net/minecraft/world/level/block/state/BlockBehaviour.java" to "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties { public static Properties of(net.minecraft.world.level.material.Material m){ return new Properties(); } } public boolean isPossibleToRespawnInThis(){ return true; } public boolean shouldCheckWeakPower(BlockState s, net.minecraft.world.level.LevelReader r, net.minecraft.core.BlockPos p, net.minecraft.core.Direction d){ return false; } public java.util.List<net.minecraft.world.item.ItemStack> getDrops(BlockState s, net.minecraft.world.level.storage.loot.LootContext.Builder b){ return null; } }",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour { public Block(Properties p){} }",
                "net/minecraft/world/level/block/DoorBlock.java" to "package net.minecraft.world.level.block; public class DoorBlock extends Block { public DoorBlock(Properties p){ super(p); } }",
                "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext { public java.util.Map<Object, Object> params; public LootTable getLootTable(net.minecraft.resources.ResourceLocation id){ return null; } public static class Builder { public Builder(net.minecraft.server.level.ServerLevel l){} public Builder(LootContext c){} public Builder withRandom(Object r){ return this; } public Builder withOptionalRandomSeed(long s){ return this; } public LootContext create(Object set){ return null; } } }",
                "net/minecraft/world/level/storage/loot/LootTable.java" to "package net.minecraft.world.level.storage.loot; public class LootTable { public java.util.List<net.minecraft.world.item.ItemStack> getRandomItems(LootContext ctx){ return null; } public void fill(net.minecraft.world.Container c, LootContext ctx){} }",
                "net/minecraft/world/level/storage/loot/LootTables.java" to "package net.minecraft.world.level.storage.loot; public class LootTables { public LootTable get(Object id){ return null; } }",
                "net/minecraft/world/level/storage/loot/parameters/LootContextParamSet.java" to "package net.minecraft.world.level.storage.loot.parameters; public class LootContextParamSet {}",
                "net/minecraft/world/level/storage/loot/parameters/LootContextParamSets.java" to "package net.minecraft.world.level.storage.loot.parameters; public class LootContextParamSets { public static final LootContextParamSet FISHING = new LootContextParamSet(); public static final LootContextParamSet CHEST = new LootContextParamSet(); }",
                "net/minecraft/world/item/CreativeModeTab.java" to "package net.minecraft.world.item; public class CreativeModeTab { public static final CreativeModeTab TAB_BUILDING_BLOCKS = new CreativeModeTab(); public CreativeModeTab(){} public CreativeModeTab(String l){} public ItemStack makeIcon(){ return null; } }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties { public Properties tab(CreativeModeTab t){ return this; } } public Item(Properties p){} public java.util.Collection<CreativeModeTab> getCreativeTabs(){ return null; } }",
                "net/minecraft/world/item/ArmorMaterial.java" to "package net.minecraft.world.item; public interface ArmorMaterial { int getDurabilityForSlot(net.minecraft.world.entity.EquipmentSlot s); int getDefenseForSlot(net.minecraft.world.entity.EquipmentSlot s); }",
                "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem extends Item { public ArmorItem(Object m, net.minecraft.world.entity.EquipmentSlot s, Properties p){ super(p); } }",
                "net/minecraft/world/item/BlockItem.java" to "package net.minecraft.world.item; public class BlockItem extends Item { public BlockItem(net.minecraft.world.level.block.Block b, Properties p){ super(p); } }",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static boolean isSame(ItemStack a, ItemStack b){ return false; } public boolean sameItemStackIgnoreDurability(ItemStack o){ return false; } }",
                "net/minecraft/world/inventory/CraftingContainer.java" to "package net.minecraft.world.inventory; public class CraftingContainer { public CraftingContainer(Object m, int w, int h){} }",
                "net/minecraft/world/Container.java" to "package net.minecraft.world; public interface Container {}",
                "net/minecraft/world/inventory/RecipeHolder.java" to "package net.minecraft.world.inventory; public interface RecipeHolder { default void awardUsedRecipes(net.minecraft.world.entity.player.Player p){} }",
                "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<C> { net.minecraft.world.item.ItemStack getResultItem(); net.minecraft.world.item.ItemStack assemble(C c); }",
                "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator {}",
                "net/minecraftforge/common/data/ExistingFileHelper.java" to "package net.minecraftforge.common.data; public class ExistingFileHelper {}",
                "net/minecraftforge/client/model/generators/BlockModelProvider.java" to "package net.minecraftforge.client.model.generators; public class BlockModelProvider { public BlockModelProvider(net.minecraft.data.DataGenerator g, String m, net.minecraftforge.common.data.ExistingFileHelper e){} }",
                "net/minecraft/client/gui/GuiComponent.java" to "package net.minecraft.client.gui; public class GuiComponent { public static void fill(com.mojang.blaze3d.vertex.PoseStack ps, int a, int b, int c, int d, int e){} public static void fillGradient(com.mojang.blaze3d.vertex.PoseStack ps, int a, int b, int c, int d, int e, int f){} public static void hLine(com.mojang.blaze3d.vertex.PoseStack ps, int a, int b, int c, int d){} public static void vLine(com.mojang.blaze3d.vertex.PoseStack ps, int a, int b, int c, int d){} public static void drawCenteredString(com.mojang.blaze3d.vertex.PoseStack ps, Font f, net.minecraft.network.chat.Component c, int x, int y, int col){} }",
                "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font { public int draw(com.mojang.blaze3d.vertex.PoseStack ps, net.minecraft.network.chat.Component c, float x, float y, int col){ return 0; } }",
                "net/minecraft/client/gui/narration/NarrationElementOutput.java" to "package net.minecraft.client.gui.narration; public interface NarrationElementOutput {}",
                "net/minecraft/client/gui/components/AbstractWidget.java" to "package net.minecraft.client.gui.components; public class AbstractWidget { public int x; public int y; public void renderButton(com.mojang.blaze3d.vertex.PoseStack ps, int mx, int my, float pt){} public void updateNarration(net.minecraft.client.gui.narration.NarrationElementOutput out){} }",
                "net/minecraft/client/gui/components/EditBox.java" to "package net.minecraft.client.gui.components; public class EditBox extends AbstractWidget { public void setFocus(boolean b){} }",
                "net/minecraft/client/gui/components/Widget.java" to "package net.minecraft.client.gui.components; public interface Widget {}",
                "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; public class Screen extends net.minecraft.client.gui.GuiComponent { public net.minecraft.client.gui.Font font; public void render(com.mojang.blaze3d.vertex.PoseStack ps, int mx, int my, float pt){} public void blit(com.mojang.blaze3d.vertex.PoseStack ps, int a, int b, int c, int d, int e, int f){} public void renderTooltip(com.mojang.blaze3d.vertex.PoseStack ps, net.minecraft.network.chat.Component c, int x, int y){} }",
                "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.java" to "package net.minecraft.client.gui.screens.inventory; public class AbstractContainerScreen<T> extends net.minecraft.client.gui.screens.Screen { protected void renderBg(com.mojang.blaze3d.vertex.PoseStack ps, float pt, int mx, int my){} protected void renderTooltip(com.mojang.blaze3d.vertex.PoseStack ps, int mx, int my){} }",
                "net/minecraft/client/gui/components/Button.java" to "package net.minecraft.client.gui.components; public class Button { public interface OnPress { void onPress(Button b); } public Button(int x, int y, int w, int h, net.minecraft.network.chat.Component c, OnPress p){} }",
                "net/minecraft/client/renderer/texture/TextureAtlas.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlas { public net.minecraft.resources.ResourceLocation location(){ return null; } }",
                "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite { public TextureAtlas atlas(){ return null; } }",
                "net/minecraft/client/renderer/entity/ItemRenderer.java" to "package net.minecraft.client.renderer.entity; public class ItemRenderer { public void renderAndDecorateFakeItem(net.minecraft.world.item.ItemStack s, int x, int y){} }",
                "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public static Minecraft getInstance(){ return null; } public net.minecraft.client.renderer.entity.ItemRenderer getItemRenderer(){ return null; } }",
                "net/minecraftforge/client/event/RenderGuiOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGuiOverlayEvent { public static class Post extends RenderGuiOverlayEvent {} public com.mojang.blaze3d.vertex.PoseStack getPoseStack(){ return null; } }",
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.20.1"),
            dir.resolve("forge-1.20.1.jar"),
            mapOf(
                "org/joml/Vector3f.java" to "package org.joml; public class Vector3f { public Vector3f rotate(Quaternionf q){ return this; } public Vector3f mul(Matrix3f m){ return this; } }",
                "org/joml/Vector4f.java" to "package org.joml; public class Vector4f { public Vector4f mul(Matrix4f m){ return this; } }",
                "org/joml/Matrix3f.java" to "package org.joml; public class Matrix3f {}",
                "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
                "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf { public Quaternionf rotationXYZ(float x, float y, float z){ return this; } }",
                "com/mojang/math/Axis.java" to "package com.mojang.math; public interface Axis { Axis YP = d -> new Object(); Object rotationDegrees(float d); }",
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public static BlockPos containing(double x, double y, double z){ return null; } public BlockPos offset(int x, int y, int z){ return this; } }",
                "net/minecraft/core/registries/BuiltInRegistries.java" to "package net.minecraft.core.registries; public class BuiltInRegistries { public static final Object ITEM = null; }",
                "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; public static final Object CREATIVE_MODE_TAB = null; public static final Object LOOT_CONDITION_TYPE = null; }",
                "net/minecraft/core/RegistryAccess.java" to "package net.minecraft.core; public class RegistryAccess { public static final RegistryAccess EMPTY = new RegistryAccess(); }",
                "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent { public static SoundEvent createVariableRangeEvent(net.minecraft.resources.ResourceLocation r){ return null; } }",
                "net/minecraft/world/damagesource/DamageTypes.java" to "package net.minecraft.world.damagesource; public interface DamageTypes { Object ON_FIRE = null; Object MAGIC = null; }",
                "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource { public boolean isIndirect(){ return false; } public boolean is(Object key){ return false; } }",
                "net/minecraft/world/damagesource/DamageSources.java" to "package net.minecraft.world.damagesource; public class DamageSources { public DamageSource generic(){ return new DamageSource(); } public DamageSource mobAttack(Object e){ return new DamageSource(); } public DamageSource playerAttack(Object p){ return new DamageSource(); } }",
                "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 { public org.joml.Vector3f toVector3f(){ return null; } }",
                "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer { public net.minecraft.world.level.storage.loot.LootDataManager getLootData(){ return null; } }",
                "net/minecraft/world/level/SignalGetter.java" to "package net.minecraft.world.level; public interface SignalGetter {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public boolean isClientSide(){ return false; } public net.minecraft.world.damagesource.DamageSources damageSources(){ return new net.minecraft.world.damagesource.DamageSources(); } public Object registryAccess(){ return null; } }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public net.minecraft.world.level.Level level(){ return null; } public boolean onGround(){ return false; } public net.minecraft.world.damagesource.DamageSources damageSources(){ return new net.minecraft.world.damagesource.DamageSources(); } public boolean hurt(net.minecraft.world.damagesource.DamageSource d, float a){ return true; } }",
                "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public void calculateEntityAnimation(boolean b){} public void indicateDamage(double x, double z){} }",
                "net/minecraft/world/entity/animal/Cat.java" to "package net.minecraft.world.entity.animal; public class Cat extends net.minecraft.world.entity.Entity { public Object getVariant(){ return null; } }",
                "net/minecraft/world/entity/animal/Rabbit.java" to "package net.minecraft.world.entity.animal; public class Rabbit extends net.minecraft.world.entity.Entity { public static class Variant { public int id(){ return 0; } } public Variant getVariant(){ return null; } }",
                "net/minecraft/world/entity/animal/MushroomCow.java" to "package net.minecraft.world.entity.animal; public class MushroomCow extends net.minecraft.world.entity.Entity { public Object getVariant(){ return null; } }",
                "net/minecraft/world/entity/animal/horse/Llama.java" to "package net.minecraft.world.entity.animal.horse; public class Llama extends net.minecraft.world.entity.Entity { public static class Variant { public int getId(){ return 0; } public static Variant byId(int id){ return null; } } public Variant getVariant(){ return null; } public void setVariant(Variant v){} }",
                "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity { public static class Abilities { public void setFlyingSpeed(float f){} } public Abilities getAbilities(){ return null; } }",
                "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; public class ServerPlayer extends net.minecraft.world.entity.Entity { public Object serverLevel(){ return null; } }",
                "net/minecraft/world/level/material/MapColor.java" to "package net.minecraft.world.level.material; public class MapColor { public static final MapColor STONE = new MapColor(); }",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState { public boolean liquid(){ return false; } }",
                "net/minecraft/world/level/block/state/BlockBehaviour.java" to "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties { public static Properties of(){ return new Properties(); } public Properties mapColor(net.minecraft.world.level.material.MapColor c){ return this; } } public boolean isPossibleToRespawnInThis(BlockState s){ return true; } }",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour { public Block(Properties p){} }",
                "net/minecraft/world/level/block/state/properties/BlockSetType.java" to "package net.minecraft.world.level.block.state.properties; public class BlockSetType { public static final BlockSetType OAK = new BlockSetType(); }",
                "net/minecraft/world/level/block/DoorBlock.java" to "package net.minecraft.world.level.block; public class DoorBlock extends Block { public DoorBlock(Properties p, net.minecraft.world.level.block.state.properties.BlockSetType b){ super(p); } }",
                "net/minecraft/world/level/storage/loot/LootParams.java" to "package net.minecraft.world.level.storage.loot; public class LootParams { public static class Builder { public Builder(Object l){} } }",
                "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext { public Object getLevel(){ return null; } public Object getQueriedLootTableId(){ return null; } public boolean hasParam(Object p){ return false; } public static class Builder { public Builder(LootParams p){} public Builder(LootContext c){} public LootContext create(Object id){ return null; } } }",
                "net/minecraft/world/level/storage/loot/LootTable.java" to "package net.minecraft.world.level.storage.loot; public class LootTable { public void fill(Object c, LootParams p, long seed){} public java.util.List<net.minecraft.world.item.ItemStack> getRandomItems(LootParams p){ return null; } public void getRandomItems(LootContext c, java.util.function.Consumer<net.minecraft.world.item.ItemStack> out){} private java.util.List<net.minecraft.world.item.ItemStack> getRandomItems(LootContext c){ return null; } }",
                "net/minecraft/world/level/storage/loot/LootDataManager.java" to "package net.minecraft.world.level.storage.loot; public class LootDataManager { public Object getLootTable(Object id){ return null; } }",
                "net/minecraft/world/level/storage/loot/parameters/LootContextParamSet.java" to "package net.minecraft.world.level.storage.loot.parameters; public class LootContextParamSet {}",
                "net/minecraft/world/item/CreativeModeTab.java" to "package net.minecraft.world.item; public class CreativeModeTab { public static class Builder {} protected CreativeModeTab(Builder b){} public static Builder builder(){ return new Builder(); } }",
                "net/minecraft/world/inventory/CraftingContainer.java" to "package net.minecraft.world.inventory; public interface CraftingContainer {}",
                "net/minecraft/world/inventory/TransientCraftingContainer.java" to "package net.minecraft.world.inventory; public class TransientCraftingContainer implements CraftingContainer { public TransientCraftingContainer(Object a, int w, int h){} }",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static boolean isSameItem(ItemStack a, ItemStack b){ return false; } }",
                "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<C> { net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.RegistryAccess r); net.minecraft.world.item.ItemStack assemble(C c, net.minecraft.core.RegistryAccess r); }",
                "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
                "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public PackOutput getPackOutput(){ return null; } }",
                "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics { public void fill(int a, int b, int c, int d, int e){} public void fillGradient(int a, int b, int c, int d, int e, int f){} public void hLine(int a, int b, int c, int d){} public void vLine(int a, int b, int c, int d){} public void drawCenteredString(Font f, Object c, int x, int y, int col){} public void blit(Object rl, int x, int y, int u, int v, int w, int h){} public void renderFakeItem(Object s, int x, int y){} public void renderTooltip(Font f, Object c, int x, int y){} }",
                "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
                "net/minecraft/client/gui/components/AbstractWidget.java" to "package net.minecraft.client.gui.components; public class AbstractWidget {}",
                "net/minecraft/client/gui/components/EditBox.java" to "package net.minecraft.client.gui.components; public class EditBox extends AbstractWidget { public void setFocused(boolean b){} }",
                "net/minecraft/client/gui/components/Renderable.java" to "package net.minecraft.client.gui.components; public interface Renderable {}",
                "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; public class Screen { public void render(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float pt){} }",
                "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.java" to "package net.minecraft.client.gui.screens.inventory; public class AbstractContainerScreen<T> extends net.minecraft.client.gui.screens.Screen { protected void renderBg(net.minecraft.client.gui.GuiGraphics g, float pt, int mx, int my){} protected void renderTooltip(net.minecraft.client.gui.GuiGraphics g, int mx, int my){} }",
                "net/minecraft/client/gui/components/Button.java" to "package net.minecraft.client.gui.components; public class Button { public static class Builder { public Builder bounds(int x, int y, int w, int h){ return this; } public Button build(){ return null; } } public static Builder builder(Object m, Object p){ return new Builder(); } }",
                "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite {}",
                "net/minecraft/client/renderer/entity/ItemRenderer.java" to "package net.minecraft.client.renderer.entity; public class ItemRenderer {}",
                "net/minecraftforge/client/event/RenderGuiOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGuiOverlayEvent { public static class Post extends RenderGuiOverlayEvent {} public net.minecraft.client.gui.GuiGraphics getGuiGraphics(){ return null; } }",
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        return lock
    }

    private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
        val classesDir = srcRoot.resolve("classes").createDirectories()
        val javaFiles = sources.map { (rel, body) ->
            val p = srcRoot.resolve("src/$rel")
            p.parent.createDirectories()
            p.writeText(body)
            p
        }
        val javac = ToolProvider.getSystemJavaCompiler()
        val fm = javac.getStandardFileManager(null, null, null)
        val units = fm.getJavaFileObjectsFromPaths(javaFiles)
        val ok = javac.getTask(null, fm, null, listOf("-d", classesDir.toString()), null, units).call()
        fm.close()
        assertTrue(ok, "Synthetic SDK stub compilation failed for $outJar")

        JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                    val entryName = classesDir.relativize(cls).toString().replace('\\', '/')
                    jar.putNextEntry(JarEntry(entryName))
                    jar.write(Files.readAllBytes(cls))
                    jar.closeEntry()
                }
            }
        }
        return outJar
    }

    @Test
    fun `migrates Wave 5B universal JOML, GeckoLib 4 renderer and layer, CreativeModeTab subclass, loot, damage, and entity rules`() {
        val temp = Files.createTempDirectory("modporter-w5b-test-")
        val sdkLock = buildSyntheticSdkLock(temp)
        val catDir = temp.resolve("w5b-cat").createDirectories()
        val geckoJar = catDir.resolve("repo/software/bernie/geckolib/geckolib-forge-1.20.1/4.4.9/geckolib-forge-1.20.1-4.4.9.jar")
        geckoJar.parent.createDirectories()
        compileStubJar(
            catDir.resolve("gecko-src"),
            geckoJar,
            mapOf(
                "software/bernie/geckolib/core/animatable/GeoAnimatable.java" to "package software.bernie.geckolib.core.animatable; public interface GeoAnimatable {}",
                "software/bernie/geckolib/core/animatable/model/CoreGeoBone.java" to "package software.bernie.geckolib.core.animatable.model; public interface CoreGeoBone { float getRotX(); void setRotX(float x); }",
                "software/bernie/geckolib/model/GeoModel.java" to "package software.bernie.geckolib.model; public abstract class GeoModel<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> {}",
                "software/bernie/geckolib/renderer/GeoEntityRenderer.java" to "package software.bernie.geckolib.renderer; public class GeoEntityRenderer<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> { public Object addRenderLayer(Object l){ return this; } }",
                "software/bernie/geckolib/renderer/layer/GeoRenderLayer.java" to "package software.bernie.geckolib.renderer.layer; public abstract class GeoRenderLayer<T extends software.bernie.geckolib.core.animatable.GeoAnimatable> { public GeoRenderLayer(Object r){} }",
            ),
        )
        val receiptsDir = catDir.resolve("receipts").createDirectories()
        val gRecFile = receiptsDir.resolve("gecko.json")
        gRecFile.writeText("""{"schemaVersion":1,"artifact":"software.bernie.geckolib:geckolib-forge-1.20.1:4.4.9","jarSha256":"${sha256(geckoJar)}"}""")
        val catFile = catDir.resolve("catalog.json")
        catFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "software.bernie.geckolib:geckolib-forge-1.19",
                  "targetPlatform": "forge@1.20.1",
                  "coordinate": "software.bernie.geckolib:geckolib-forge-1.20.1:4.4.9",
                  "repository": "repo",
                  "sha256": "${sha256(geckoJar)}",
                  "upstreamUrl": "https://example.invalid/gecko",
                  "sourceRevision": "${sha256(geckoJar)}",
                  "license": "MIT",
                  "packagePrefixes": ["software.bernie.geckolib."],
                  "validationReceipt": "receipts/gecko.json",
                  "validationReceiptSha256": "${sha256(gRecFile)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent(),
        )
        val modDir = temp.resolve("w5b-mod").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.2.8'
                implementation fg.deobf("software.bernie.geckolib:geckolib-forge-1.19:3.1.39")
            }
            """.trimIndent(),
        )
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText(
            """
            loaderVersion="[43,)"
            [[mods]]
            modId="samplew5b"
            version="1.0.0"
            """.trimIndent(),
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/w5b").createDirectories()

        pkgDir.resolve("SampleGroup.java").writeText(
            """
            package com.example.w5b;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.ItemStack;
            public class SampleGroup extends CreativeModeTab {
                public SampleGroup() {
                    super("sample_items");
                }
                @Override
                public ItemStack makeIcon() {
                    return ItemStack.EMPTY;
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleMain.java").writeText(
            """
            package com.example.w5b;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraftforge.fml.common.Mod;
            @Mod("samplew5b")
            public class SampleMain {
                public static final CreativeModeTab SAMPLE_GROUP = new SampleGroup();
                public SampleMain() {}
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleItems.java").writeText(
            """
            package com.example.w5b;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.RegistryObject;
            import static com.example.w5b.SampleMain.SAMPLE_GROUP;
            public class SampleItems {
                public static final Item.Properties PROPS = new Item.Properties().tab(SAMPLE_GROUP);
                public static final RegistryObject<Item> BLADE = register(() -> new Item(PROPS));
                private static RegistryObject<Item> register(java.util.function.Supplier<Item> s) { return null; }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleEffects.java").writeText(
            """
            package com.example.w5b;
            import com.mojang.math.Matrix3f;
            import com.mojang.math.Matrix4f;
            import com.mojang.math.Vector3f;
            import com.mojang.math.Vector4f;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Registry;
            import net.minecraft.util.Mth;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.animal.horse.Llama;
            import net.minecraft.world.entity.player.Player;
            public class SampleEffects {
                public static Object COND_REG = Registry.LOOT_ITEM_REGISTRY;
                public static void check(DamageSource src, LivingEntity attacker, LivingEntity target, Llama llama, Matrix3f m3, Matrix4f m4) {
                    if (src == DamageSource.ON_FIRE) return;
                    if (src != DamageSource.MAGIC) return;
                    DamageSource echo = DamageSource.mobAttack(attacker);
                    if (attacker instanceof Player) {
                        echo = DamageSource.playerAttack((Player) attacker);
                    }
                    target.hurt(echo, 1.0F);
                    target.calculateEntityAnimation(target, false);
                    double xr = 1.0D;
                    double zr = 2.0D;
                    target.hurtDir = (float) (Mth.atan2(zr, xr) * 57.2957763671875D - (double) target.getYRot());
                    llama.setVariant(2);
                    BlockPos p = target.blockPosition().offset(xr, 0.0D, zr);
                    Vector3f v3 = new Vector3f(1f, 0f, 0f);
                    v3.transform(m3);
                    Vector4f v4 = new Vector4f(1f, 0f, 0f, 1f);
                    v4.transform(m4);
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleLoot.java").writeText(
            """
            package com.example.w5b;
            import com.google.common.collect.Sets;
            import net.minecraft.core.BlockPos;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.Container;
            import net.minecraft.world.level.storage.loot.LootContext;
            import net.minecraft.world.level.storage.loot.LootTable;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
            import net.minecraft.world.phys.Vec3;
            import java.util.Map;
            import java.util.Set;
            public class SampleLoot {
                public static void fillLoot(ServerLevel level, BlockPos pos, long seed, Container c, LootTable table, ResourceLocation id) {
                    LootContext.Builder b = new LootContext.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(pos)).withOptionalRandomSeed(seed);
                    table.fill(c, b.create(LootContextParamSets.CHEST));
                    LootContext ctx = new LootContext.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(pos)).create(LootContextParamSets.CHEST);
                    LootTable t2 = ctx.getLootTable(id);
                }
                public static List<net.minecraft.world.item.ItemStack> rollCtx(LootTable table, LootContext ctx) {
                    return table.getRandomItems(ctx);
                }
                private static boolean hasAll(LootContext originContext) {
                    Map<LootContextParam<?>, Object> originParams = originContext.params;
                    Set<LootContextParam<?>> set1 = Sets.difference(LootContextParamSets.CHEST.getRequired(), originParams.keySet());
                    return set1.isEmpty();
                }
                protected static LootContext copy(LootContext oldCtx, ResourceLocation qid) {
                    return new LootContext.Builder(oldCtx).create(LootContextParamSets.CHEST);
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleRawModel.java").writeText(
            """
            package com.example.w5b;
            import net.minecraft.resources.ResourceLocation;
            import software.bernie.geckolib3.core.event.predicate.AnimationEvent;
            import software.bernie.geckolib3.core.processor.IBone;
            import software.bernie.geckolib3.model.AnimatedGeoModel;
            public class SampleRawModel extends AnimatedGeoModel {
                @Override public ResourceLocation getAnimationResource(Object o) { return null; }
                @Override public ResourceLocation getModelResource(Object o) { return null; }
                @Override public ResourceLocation getTextureResource(Object o) { return null; }
                public void tweak(IBone head) {
                    head.setRotationX(head.getRotationX() + 1.0F);
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleEntityRenderer.java").writeText(
            """
            package com.example.w5b;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.resources.ResourceLocation;
            import software.bernie.geckolib3.renderers.geo.GeoEntityRenderer;
            public class SampleEntityRenderer extends GeoEntityRenderer<Object> {
                public SampleEntityRenderer() {
                    this.addLayer(new SampleGlowLayer<>(this));
                }
                @Override
                public RenderType getRenderType(Object animatable, float partialTicks, PoseStack stack, MultiBufferSource buf, VertexConsumer vc, int light, ResourceLocation tex) {
                    return null;
                }
                @Override
                public void renderEarly(Object animatable, PoseStack stack, float partialTicks, MultiBufferSource buf, VertexConsumer vc, int light, int overlay, float r, float g, float b, float a) {
                    stack.scale(1.0F, 1.0F, 1.0F);
                }
            }
            """.trimIndent(),
        )
        pkgDir.resolve("SampleGlowLayer.java").writeText(
            """
            package com.example.w5b;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.resources.ResourceLocation;
            import software.bernie.geckolib3.core.IAnimatable;
            import software.bernie.geckolib3.renderers.geo.GeoLayerRenderer;
            import software.bernie.geckolib3.renderers.geo.IGeoRenderer;
            public class SampleGlowLayer<T extends IAnimatable> extends GeoLayerRenderer<T> {
                public SampleGlowLayer(IGeoRenderer<T> r) { super(r); }
                @Override
                public void render(PoseStack stack, MultiBufferSource buf, int light, T entity, float limb, float limbAmt, float pt, float age, float yaw, float pitch) {
                    Object m = this.getEntityModel();
                    renderModel(m, null, stack, buf, light, entity, pt, 1.0F, 1.0F, 1.0F);
                }
                @Override
                public RenderType getRenderType(ResourceLocation tex) {
                    return null;
                }
            }
            """.trimIndent(),
        )

        val catalog = com.modporter.dependencies.PortCandidateCatalog.load(catFile)
        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val report = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")

        val group = pkgDir.resolve("SampleGroup.java").readText()
        assertTrue("super(CreativeModeTab.builder()" in group && "makeIcon" !in group, group)

        val main = pkgDir.resolve("SampleMain.java").readText()
        assertTrue("CREATIVE_MODE_TAB" in main && "SampleMain.SAMPLE_GROUP" in main, main)

        val items = pkgDir.resolve("SampleItems.java").readText()
        assertTrue("event.accept(BLADE);" in items && "event.accept(PROPS);" !in items, items)
        assertTrue("SampleMain.SAMPLE_GROUP" in items, items)

        val effects = pkgDir.resolve("SampleEffects.java").readText()
        assertTrue("Registries.LOOT_CONDITION_TYPE" in effects, effects)
        assertTrue("src.is(DamageTypes.ON_FIRE)" in effects && "!src.is(DamageTypes.MAGIC)" in effects, effects)
        assertTrue("((Player) attacker).damageSources().playerAttack((Player) attacker)" in effects, effects)
        assertTrue("target.calculateEntityAnimation(false);" in effects, effects)
        assertTrue("target.indicateDamage(xr, zr);" in effects, effects)
        assertTrue("llama.setVariant(Llama.Variant.byId(2));" in effects, effects)
        assertTrue("offset(BlockPos.containing(xr, 0.0D, zr))" in effects, effects)
        assertTrue("v3.mul(m3);" in effects && "v4.mul(m4);" in effects, effects)

        val loot = pkgDir.resolve("SampleLoot.java").readText()
        assertTrue("new LootParams.Builder(level)" in loot, loot)
        assertTrue("withOptionalRandomSeed" !in loot, loot)
        assertTrue("table.fill(c, b.create(LootContextParamSets.CHEST), seed);" in loot, loot)
        assertTrue("LootParams ctx = new LootParams.Builder(level)" in loot, loot)
        assertTrue("ctx.getLevel().getServer().getLootData().getLootTable(id)" in loot, loot)
        assertTrue("table.getRandomItems(ctx, _mpLootItems::add);" in loot && "return _mpLootItems;" in loot, loot)
        assertTrue("LootContextParamSets.CHEST.getRequired().stream().allMatch(originContext::hasParam)" in loot, loot)
        assertTrue("new LootContext.Builder(oldCtx).create(oldCtx.getQueriedLootTableId())" in loot, loot)

        val rawModel = pkgDir.resolve("SampleRawModel.java").readText()
        assertTrue("class SampleRawModel<T extends GeoAnimatable> extends GeoModel<T>" in rawModel, rawModel)
        assertTrue("getAnimationResource(T o)" in rawModel, rawModel)
        assertTrue("head.setRotX(head.getRotX() + 1.0F);" in rawModel, rawModel)

        val entityRenderer = pkgDir.resolve("SampleEntityRenderer.java").readText()
        assertTrue("this.addRenderLayer(" in entityRenderer, entityRenderer)
        assertTrue("getRenderType(Object animatable, ResourceLocation tex, MultiBufferSource buf, float partialTicks)" in entityRenderer, entityRenderer)
        assertTrue("public void preRender(" in entityRenderer && "BakedGeoModel _mpModel" in entityRenderer, entityRenderer)

        val glowLayer = pkgDir.resolve("SampleGlowLayer.java").readText()
        assertTrue("this.getGeoModel()" in glowLayer, glowLayer)
        assertTrue("this.getRenderer().reRender(" in glowLayer, glowLayer)
        assertTrue("BakedGeoModel _mpBakedModel" in glowLayer, glowLayer)
        assertFalse("@Override\n    public RenderType getRenderType(" in glowLayer, glowLayer)
    }

    @Test
    fun `stages mandatory transitive mods_toml dependencies from catalog as implementation fg_deobf`() {
        val sdkDir = temp.resolve("sdk-transitive").createDirectories()
        val srcJar = compileStubJar(
            sdkDir.resolve("src-1.19.2"),
            sdkDir.resolve("forge-1.19.2.jar"),
            mapOf("net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}"),
        )
        val dstJar = compileStubJar(
            sdkDir.resolve("dst-1.20.1"),
            sdkDir.resolve("forge-1.20.1.jar"),
            mapOf("net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public int targetMarker(){ return 1; } }"),
        )
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )

        val catDir = temp.resolve("cat-transitive").createDirectories()
        fun writeStubModJar(rel: String, modId: String, version: String, extraDepsToml: String): Path {
            val jar = catDir.resolve(rel)
            jar.parent.createDirectories()
            val toml = """
                modLoader = "javafml"
                loaderVersion = "[47,)"
                license = "MIT"
                [[mods]]
                modId = "$modId"
                version = "$version"
                displayName = "$modId"
                description = "stub"
                [[dependencies.$modId]]
                modId = "forge"
                mandatory = true
                versionRange = "[47,)"
                ordering = "NONE"
                side = "BOTH"
                $extraDepsToml
            """.trimIndent()
            java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("META-INF/mods.toml"))
                zos.write(toml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            return jar
        }

        val depA = writeStubModJar(
            "repo/com/example/depa/1.20.1-1.0.0/depa-1.20.1-1.0.0.jar",
            "dep_alpha",
            "1.0.0",
            """
            [[dependencies.dep_alpha]]
            modId = "dep_beta"
            mandatory = true
            versionRange = "[1.0,)"
            ordering = "NONE"
            side = "BOTH"
            [[dependencies.dep_alpha]]
            modId = "dep_opt"
            mandatory = false
            versionRange = "[1.0,)"
            ordering = "NONE"
            side = "BOTH"
            """.trimIndent(),
        )
        val depB = writeStubModJar(
            "repo/com/example/depb/1.20.1-2.0.0/depb-1.20.1-2.0.0.jar",
            "dep_beta",
            "2.0.0",
            """
            [[dependencies.dep_beta]]
            modId = "dep_gamma"
            mandatory = true
            versionRange = "[1.0,)"
            ordering = "NONE"
            side = "BOTH"
            """.trimIndent(),
        )
        val depC = writeStubModJar(
            "repo/com/example/depc/1.20.1-3.0.0/depc-1.20.1-3.0.0.jar",
            "dep_gamma",
            "3.0.0",
            "",
        )
        val depOpt = writeStubModJar(
            "repo/com/example/depopt/1.20.1-1.0.0/depopt-1.20.1-1.0.0.jar",
            "dep_opt",
            "1.0.0",
            "",
        )
        fun writeReceipt(name: String, coord: String, jar: Path): Pair<String, String> {
            val rp = catDir.resolve("receipts/$name.json")
            rp.parent.createDirectories()
            rp.writeText("""{"schemaVersion":1,"artifact":"$coord","jarSha256":"${sha256(jar)}"}""")
            return "receipts/$name.json" to sha256(rp)
        }
        val (ra, rha) = writeReceipt("depa", "com.example:depa:1.20.1-1.0.0", depA)
        val (rb, rhb) = writeReceipt("depb", "com.example:depb:1.20.1-2.0.0", depB)
        val (rc, rhc) = writeReceipt("depc", "com.example:depc:1.20.1-3.0.0", depC)
        val (ro, rho) = writeReceipt("depopt", "com.example:depopt:1.20.1-1.0.0", depOpt)
        val catalog = catDir.resolve("catalog.json")
        catalog.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {"sourceModule":"com.example:depa","targetPlatform":"forge@1.20.1","coordinate":"com.example:depa:1.20.1-1.0.0","repository":"repo","sha256":"${sha256(depA)}","upstreamUrl":"https://example.invalid/a","sourceRevision":"${sha256(depA)}","license":"MIT","packagePrefixes":["com.example.depa."],"validationReceipt":"$ra","validationReceiptSha256":"$rha","producer":"ModPorter","transitive":true},
                {"sourceModule":"com.example:depb","targetPlatform":"forge@1.20.1","coordinate":"com.example:depb:1.20.1-2.0.0","repository":"repo","sha256":"${sha256(depB)}","upstreamUrl":"https://example.invalid/b","sourceRevision":"${sha256(depB)}","license":"MIT","packagePrefixes":["com.example.depb."],"validationReceipt":"$rb","validationReceiptSha256":"$rhb","producer":"ModPorter","transitive":false},
                {"sourceModule":"com.example:depc","targetPlatform":"forge@1.20.1","coordinate":"com.example:depc:1.20.1-3.0.0","repository":"repo","sha256":"${sha256(depC)}","upstreamUrl":"https://example.invalid/c","sourceRevision":"${sha256(depC)}","license":"MIT","packagePrefixes":["com.example.depc."],"validationReceipt":"$rc","validationReceiptSha256":"$rhc","producer":"ModPorter","transitive":false},
                {"sourceModule":"com.example:depopt","targetPlatform":"forge@1.20.1","coordinate":"com.example:depopt:1.20.1-1.0.0","repository":"repo","sha256":"${sha256(depOpt)}","upstreamUrl":"https://example.invalid/o","sourceRevision":"${sha256(depOpt)}","license":"MIT","packagePrefixes":["com.example.depopt."],"validationReceipt":"$ro","validationReceiptSha256":"$rho","producer":"ModPorter","transitive":false}
              ]
            }
            """.trimIndent(),
        )

        val project = temp.resolve("proj-transitive").createDirectories()
        project.resolve("gradle.properties").writeText("org.gradle.jvmargs=-Xmx1G\n")
        project.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
            }
            minecraft {
                mappings channel: 'official', version: '1.19.2'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.3.0'
                implementation fg.deobf('com.example:depa:1.19.2-1.0.0')
            }
            """.trimIndent(),
        )
        val resDir = project.resolve("src/main/resources/META-INF").createDirectories()
        resDir.resolve("mods.toml").writeText(
            """
            modLoader = "javafml"
            loaderVersion = "[43,)"
            license = "MIT"
            [[mods]]
            modId = "samplemod"
            version = "1.0.0"
            displayName = "Sample"
            description = "stub"
            """.trimIndent(),
        )

        val portCatalog = com.modporter.dependencies.PortCandidateCatalog.load(catalog)
        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val report = MigrationEngine.run(project, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = portCatalog), dryRun = false)
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")

        val updatedBuild = project.resolve("build.gradle").readText()
        assertTrue("implementation fg.deobf('blank:depa-1.20.1:1.0.0')" in updatedBuild, updatedBuild)
        assertTrue("implementation fg.deobf('blank:depb-1.20.1:2.0.0')" in updatedBuild, updatedBuild)
        assertTrue("implementation fg.deobf('blank:depc-1.20.1:3.0.0')" in updatedBuild, updatedBuild)
        assertFalse("depopt" in updatedBuild, updatedBuild)
        assertTrue(Files.isRegularFile(project.resolve("libs/depb-1.20.1-2.0.0.jar")))
        assertTrue(Files.isRegularFile(project.resolve("libs/depc-1.20.1-3.0.0.jar")))
        assertFalse(Files.exists(project.resolve("libs/depopt-1.20.1-1.0.0.jar")))
    }

    @Test
    fun `preserves newline between unparenthesized ForgeGradle and mixingradle classpath entries`() {
        val sample = """
            buildscript {
                repositories {
                    maven { url = 'https://maven.minecraftforge.net' }
                }
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+', changing: true
                    classpath group: 'org.spongepowered', name: 'mixingradle', version: '0.7-SNAPSHOT'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'org.spongepowered.mixin'
        """.trimIndent()
        val pass = Forge1192ToForge1201GradleBuildPass(Forge1192SdkContext())
        val rewritten = pass.rewriteBuildGradle(sample, hasMixinConfig = true, atPaths = emptyList())
        assertTrue("classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.54'\n        classpath 'org.spongepowered:mixingradle:0.7.38'" in rewritten, rewritten)
    }

    @Test
    fun `emits blocks atlas entries only for existing non-vanilla custom model texture paths`(@TempDir root: Path) {
        val res = root.resolve("src/main/resources")
        fun put(rel: String, text: String = "png") {
            val f = res.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        put("assets/demo/textures/items/custom_tool.png")
        put("assets/demo/textures/item/standard_item.png")
        put("assets/demo/textures/block/standard_block.png")
        put("assets/demo/textures/misc/already_listed.png")
        put("assets/demo/textures/dirpref/covered.png")
        put(
            "assets/demo/models/item/custom_tool.json",
            """{"parent":"minecraft:item/generated","textures":{"layer0":"demo:items/custom_tool","layer1":"#layer0","miss":"demo:items/does_not_exist","std":"demo:item/standard_item","blk":"demo:block/standard_block","van":"minecraft:items/vanilla","dup":"demo:misc/already_listed","dir":"demo:dirpref/covered"}}""",
        )
        put(
            "assets/minecraft/atlases/blocks.json",
            """{"sources":[{"type":"single","resource":"demo:misc/already_listed"},{"type":"directory","source":"dirpref","prefix":"dirpref/"}]}""",
        )
        val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
        val dry = pass.analyze(root)
        assertEquals(1, dry.changes.size)
        assertTrue(dry.errors.isEmpty(), dry.errors.toString())
        val applied = pass.apply(root)
        assertEquals(1, applied.changes.size)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        val atlasText = res.resolve("assets/minecraft/atlases/blocks.json").readText()
        assertTrue("\"demo:items/custom_tool\"" in atlasText, atlasText)
        assertTrue("\"demo:misc/already_listed\"" in atlasText, atlasText)
        assertFalse("does_not_exist" in atlasText, atlasText)
        assertFalse("standard_item" in atlasText, atlasText)
        assertFalse("standard_block" in atlasText, atlasText)
        assertFalse("minecraft:items/vanilla" in atlasText, atlasText)
        assertFalse("dirpref/covered" in atlasText, atlasText)
        // Idempotent on second run
        val second = pass.apply(root)
        assertTrue(second.changes.isEmpty())
        assertTrue(second.errors.isEmpty())
    }

    @Test
    fun `does not treat directory prefix alone as coverage when sourcePath backing texture is missing`(@TempDir root: Path) {
        val res = root.resolve("src/main/resources")
        fun put(rel: String, text: String = "png") {
            val f = res.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        put("assets/example/textures/odd/example.png")
        put("assets/example/textures/uncovered/example.png")
        put(
            "assets/demo/models/item/demo.json",
            """{"parent":"minecraft:item/generated","textures":{"layer0":"example:odd/example","layer1":"example:uncovered/example"}}""",
        )
        put(
            "assets/minecraft/atlases/blocks.json",
            """{"sources":[{"type":"directory","source":"otherfolder","prefix":"odd/"}]}""",
        )
        val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
        val applied = pass.apply(root)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertEquals(1, applied.changes.size)
        val atlasText = res.resolve("assets/minecraft/atlases/blocks.json").readText()
        assertTrue("\"source\": \"otherfolder\"" in atlasText, atlasText)
        assertTrue("\"prefix\": \"odd/\"" in atlasText, atlasText)
        assertTrue("\"example:odd/example\"" in atlasText, atlasText)
        assertTrue("\"example:uncovered/example\"" in atlasText, atlasText)
        val again = pass.apply(root)
        assertTrue(again.changes.isEmpty())
        assertTrue(again.errors.isEmpty())
        assertEquals(atlasText, res.resolve("assets/minecraft/atlases/blocks.json").readText())
    }

    @Test
    fun `preserves valid directory, alias, unstitch, paletted_permutations and cross-namespace coverage`(@TempDir root: Path) {
        val res = root.resolve("src/main/resources")
        fun put(rel: String, text: String = "png") {
            val f = res.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        // Directory same-name different-source alias (both backing PNGs exist)
        put("assets/example/textures/otherfolder/example.png")
        put("assets/example/textures/odd/example.png")
        // Empty-prefix directory source
        put("assets/example/textures/custom/flat/icon.png")
        put("assets/example/textures/flat/icon.png")
        // Non-slash prefix must NOT falsely cover odd_slash/item
        put("assets/example/textures/nonslash/item.png")
        put("assets/example/textures/nonslash_dir/item.png")
        // Single alias (even though target-path PNG also exists)
        put("assets/example/textures/alt/foo.png")
        put("assets/example/textures/aliased/target.png")
        // Unstitch
        put("assets/example/textures/sheets/atlas.png")
        put("assets/example/textures/unstitched/tile.png")
        // Paletted permutations
        put("assets/example/textures/pal/base.png")
        put("assets/example/textures/pal/key.png")
        put("assets/example/textures/pal/gold_pal.png")
        put("assets/example/textures/pal/base_gold.png")
        // Cross-namespace uncovered sprite
        put("assets/mod_b/textures/custom/tex.png")
        // Same-path dir covered
        put("assets/example/textures/items/sword.png")

        put(
            "assets/mod_a/models/item/all.json",
            """{
                "textures": {
                    "a": "example:odd/example",
                    "b": "example:flat/icon",
                    "c": "example:nonslash_dir/item",
                    "d": "example:aliased/target",
                    "e": "example:unstitched/tile",
                    "f": "example:pal/base_gold",
                    "g": "mod_b:custom/tex",
                    "h": "example:items/sword"
                }
            }""",
        )
        put(
            "assets/minecraft/atlases/blocks.json",
            """{"sources":[
                {"type":"directory","source":"otherfolder","prefix":"odd/"},
                {"type":"directory","source":"custom","prefix":""},
                {"type":"directory","source":"nonslash","prefix":"nonslash"},
                {"type":"single","resource":"example:alt/foo","sprite":"example:aliased/target"},
                {"type":"unstitch","resource":"example:sheets/atlas","regions":[{"sprite":"example:unstitched/tile","x":0,"y":0,"width":16,"height":16}]},
                {"type":"paletted_permutations","textures":["example:pal/base"],"palette_key":"example:pal/key","permutations":{"gold":"example:pal/gold_pal"}},
                {"type":"directory","source":"items","prefix":"items/"}
            ]}""",
        )
        val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
        val applied = pass.apply(root)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertEquals(1, applied.changes.size)
        val atlasText = res.resolve("assets/minecraft/atlases/blocks.json").readText()
        // Only nonslash_dir/item (prefix didn't match path segment) and mod_b:custom/tex should be added
        assertTrue("\"resource\": \"example:nonslash_dir/item\"" in atlasText, atlasText)
        assertTrue("\"resource\": \"mod_b:custom/tex\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:odd/example\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:flat/icon\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:aliased/target\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:unstitched/tile\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:pal/base_gold\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:items/sword\"" in atlasText, atlasText)
        // Original alias preserved
        assertTrue("\"resource\": \"example:alt/foo\"" in atlasText, atlasText)
        assertTrue("\"sprite\": \"example:aliased/target\"" in atlasText, atlasText)
    }

    @Test
    fun `preserves explicit source filter intent and later re-additions`(@TempDir root: Path) {
        val res = root.resolve("src/main/resources")
        fun put(rel: String, text: String = "png") {
            val f = res.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        put("assets/example/textures/filtered_after_dir/a.png")
        put("assets/example/textures/standalone_filter/b.png")
        put("assets/example/textures/readded/c.png")
        put("assets/example/textures/other_ns_filter/d.png")
        put("assets/example/textures/uncovered/e.png")
        put(
            "assets/example/models/item/filter_test.json",
            """{"textures":{"a":"example:filtered_after_dir/a","b":"example:standalone_filter/b","c":"example:readded/c","d":"example:other_ns_filter/d","e":"example:uncovered/e"}}""",
        )
        put(
            "assets/minecraft/atlases/blocks.json",
            """{"sources":[
                {"type":"directory","source":"filtered_after_dir","prefix":"filtered_after_dir/"},
                {"type":"filter","pattern":{"namespace":"example","path":"filtered_after_dir/a"}},
                {"type":"filter","pattern":{"namespace":"example","path":"standalone_filter/"}},
                {"type":"filter","pattern":{"namespace":"example","path":"readded/"}},
                {"type":"single","resource":"example:readded/c"},
                {"type":"filter","pattern":{"namespace":"other","path":"other_ns_filter/"}}
            ]}""",
        )
        val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
        val applied = pass.apply(root)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertEquals(1, applied.changes.size)
        val atlasText = res.resolve("assets/minecraft/atlases/blocks.json").readText()
        assertTrue("\"resource\": \"example:other_ns_filter/d\"" in atlasText, atlasText)
        assertTrue("\"resource\": \"example:uncovered/e\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:filtered_after_dir/a\"" in atlasText, atlasText)
        assertFalse("\"resource\": \"example:standalone_filter/b\"" in atlasText, atlasText)
        assertEquals(1, Regex(""""resource": "example:readded/c"""").findAll(atlasText).count(), atlasText)
    }

    @Test
    fun `refuses unprovable, ambiguous, malformed, or duplicate blocks atlas configurations without mutating files`() {
        val cases = listOf(
            "missing-single-alias" to """{"sources":[{"type":"single","resource":"example:alt/missing","sprite":"example:odd/example"}]}""",
            "unknown-source-type" to """{"sources":[{"type":"custommod:dynamic"}]}""",
            "empty-directory-source" to """{"sources":[{"type":"directory","source":"","prefix":"odd/"}]}""",
            "trailing-slash-directory-source" to """{"sources":[{"type":"directory","source":"otherfolder/","prefix":"odd/"}]}""",
            "invalid-filter-regex" to """{"sources":[{"type":"filter","pattern":{"path":"[unclosed"}}]}""",
            "blanket-filter" to """{"sources":[{"type":"filter","pattern":{}}]}""",
            "malformed-json" to """{not valid json""",
            "non-array-sources" to """{"sources":{}}""",
        )
        for ((name, atlasJson) in cases) {
            val root = Files.createTempDirectory(temp, "atlas-refuse-$name-")
            val res = root.resolve("src/main/resources")
            res.resolve("assets/example/textures/odd").createDirectories().resolve("example.png").writeText("png")
            res.resolve("assets/example/models/item").createDirectories().resolve("demo.json")
                .writeText("""{"textures":{"layer0":"example:odd/example"}}""")
            val atlas = res.resolve("assets/minecraft/atlases").createDirectories().resolve("blocks.json")
            atlas.writeText(atlasJson)
            val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
            val resApply = pass.apply(root)
            assertTrue(resApply.errors.isNotEmpty(), "Expected refusal for $name, got errors=${resApply.errors}")
            assertTrue(resApply.changes.isEmpty(), "Expected zero changes for $name, got ${resApply.changes}")
            assertEquals(atlasJson, atlas.readText(), "Expected unmodified blocks.json for $name")
        }

        // Duplicate blocks.json across resource roots
        val dupRoot = Files.createTempDirectory(temp, "atlas-dup-roots-")
        dupRoot.resolve("build.gradle").writeText(
            """
            sourceSets {
                main {
                    resources {
                        srcDir 'src/generated/resources'
                    }
                }
            }
            """.trimIndent(),
        )
        val mainAtlas = dupRoot.resolve("src/main/resources/assets/minecraft/atlases").createDirectories().resolve("blocks.json")
        val genAtlas = dupRoot.resolve("src/generated/resources/assets/minecraft/atlases").createDirectories().resolve("blocks.json")
        mainAtlas.writeText("""{"sources":[]}""")
        genAtlas.writeText("""{"sources":[]}""")
        dupRoot.resolve("src/main/resources/assets/example/textures/odd").createDirectories().resolve("example.png").writeText("png")
        dupRoot.resolve("src/main/resources/assets/example/models/item").createDirectories().resolve("demo.json")
            .writeText("""{"textures":{"layer0":"example:odd/example"}}""")
        val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
        val dupResult = pass.apply(dupRoot)
        assertTrue(dupResult.errors.isNotEmpty(), "Expected duplicate blocks.json refusal")
        assertTrue(dupResult.changes.isEmpty())
    }

    @Test
    fun `ignores unrelated non-model json and leaves custom atlas untouched when no custom sprites are needed`(@TempDir root: Path) {
        val res = root.resolve("src/main/resources")
        fun put(rel: String, text: String = "png") {
            val f = res.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        put("assets/example/textures/odd/example.png")
        put("assets/example/lang/en_us.json", """{"textures":{"layer0":"example:odd/example"}}""")
        put("assets/example/blockstates/demo.json", """{"textures":{"layer0":"example:odd/example"}}""")
        put("data/example/recipes/demo.json", """{"textures":{"layer0":"example:odd/example"}}""")
        val customAtlas = """{"sources":[{"type":"custommod:leave_me_alone"}]}"""
        put("assets/minecraft/atlases/blocks.json", customAtlas)
        val pass = Forge1192ToForge1201ResourcePass(Forge1192SdkContext())
        val applied = pass.apply(root)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertTrue(applied.changes.isEmpty())
        assertEquals(customAtlas, res.resolve("assets/minecraft/atlases/blocks.json").readText())
    }

    @Test fun `migrates uncaptured DeferredRegister, properties helpers, static fields, and void forwarders for creative tabs without guessing`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk-ct"))
        val modDir = temp.resolve("ctmod").createDirectories()
        val srcRoot = modDir.resolve("src/main/java/demo").createDirectories()
        modDir.resolve("src/main/resources/META-INF").createDirectories().resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            [[mods]]
            modId="demo"
            version="1.0.0"
            """.trimIndent()
        )
        srcRoot.resolve("DemoMod.java").writeText(
            """
            package demo;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            @Mod("demo")
            public class DemoMod {
                public static final CreativeModeTab TAB_A = new CreativeModeTab("tabA") {
                    @Override public ItemStack makeIcon() { return new ItemStack(Items.STONE); }
                };
                public static final CreativeModeTab TAB_B = new CreativeModeTab("tabB") {
                    @Override public ItemStack makeIcon() { return new ItemStack(Items.DIRT); }
                };
                public DemoMod() {
                    IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
                    Registries.init();
                    ModContent.init();
                    ModSpawns.SPAWN_EGGS.register(bus);
                    ModArmor.ITEMS.register(bus);
                }
            }
            """.trimIndent()
        )
        // Pattern A: bare ExpressionStmt + local var + map.put + static method tab expr + ungrouped item + separated tabs
        srcRoot.resolve("Registries.java").writeText(
            """
            package demo;
            import java.util.HashMap;
            import java.util.Map;
            import java.util.function.Supplier;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class Registries {
                public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "demo");
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static final Map<String, RegistryObject<Item>> REG_ITEMS = new HashMap<>();
                public static CreativeModeTab getTabA() { return DemoMod.TAB_A; }
                public static void init() {}
                public static <T extends Item> void addItem(String name, Supplier<T> sup) {
                    REG_ITEMS.put(name, ITEMS.register(name, sup));
                }
                public static void registerLocalAndPut(String k, Block b) {
                    RegistryObject<Item> localObj = ITEMS.register(k + "_local", () -> new BlockItem(b, new Item.Properties().tab(getTabA())));
                    REG_ITEMS.put(k + "_local", localObj);
                    REG_ITEMS.put(k + "_put", ITEMS.register(k + "_put", () -> new BlockItem(b, new Item.Properties().tab(DemoMod.TAB_B))));
                    ITEMS.register(k + "_ungrouped", () -> new Item(new Item.Properties()));
                }
                public static void registerNonItem(String k) {
                    BLOCKS.register(k, () -> new Block(Block.Properties.of(net.minecraft.world.level.material.Material.STONE)));
                }
            }
            """.trimIndent()
        )
        // Pattern A bare ExpressionStmt in helper (like dungeons-mobs ModEntityTypes.registerEntity)
        srcRoot.resolve("ModSpawns.java").writeText(
            """
            package demo;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import static demo.DemoMod.TAB_A;
            public class ModSpawns {
                public static final DeferredRegister<Item> SPAWN_EGGS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static void registerEgg(String key) {
                    SPAWN_EGGS.register(key + "_spawn_egg", () -> new Item(new Item.Properties().tab(TAB_A)));
                }
            }
            """.trimIndent()
        )
        // Pattern B/C: static Item.Properties helper + void forwarder + direct .tab in forwarder + ungrouped forwarder call
        srcRoot.resolve("ModContent.java").writeText(
            """
            package demo;
            import net.minecraft.world.item.Item;
            public class ModContent {
                public static class detail {
                    private static Item.Properties defaultProps() {
                        return (new Item.Properties()).tab(Registries.getTabA());
                    }
                    private static Item.Properties conditionalProps(boolean flag) {
                        return flag ? new Item.Properties().tab(DemoMod.TAB_A) : new Item.Properties();
                    }
                }
                public static void init() {
                    Registries.addItem("helper_item", () -> new Item(detail.defaultProps()));
                    Registries.addItem("direct_fwd_item", () -> new Item(new Item.Properties().tab(DemoMod.TAB_B)));
                    Registries.addItem("ungrouped_fwd_item", () -> new Item(new Item.Properties()));
                    Registries.addItem("cond_fwd_item", () -> new Item(new Item.Properties().tab(true ? DemoMod.TAB_A : DemoMod.TAB_B)));
                    Registries.addItem("conflicting_item", () -> new Item(new Item.Properties().tab(DemoMod.TAB_A).tab(DemoMod.TAB_B)));
                    MyFakeHelper.addItem("fake_item", () -> new Item(detail.defaultProps()));
                }
            }
            """.trimIndent()
        )
        // Same-name unrelated helper MUST stay untouched
        srcRoot.resolve("MyFakeHelper.java").writeText(
            """
            package demo;
            import java.util.function.Supplier;
            import net.minecraft.world.item.Item;
            public class MyFakeHelper {
                public static void addItem(String name, Supplier<Item> sup) {
                    sup.get();
                }
            }
            """.trimIndent()
        )
        // Static final Item.Properties field + RegistryObject forwarder with null guard + no duplication of static field
        srcRoot.resolve("ModArmor.java").writeText(
            """
            package demo;
            import java.util.function.Supplier;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class ModArmor {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static final Item.Properties ARMOR_PROPS = new Item.Properties().tab(DemoMod.TAB_B);
                public static final RegistryObject<Item> STATIC_HELM = registerArmor("static_helm", () -> new Item(ARMOR_PROPS));
                public static final RegistryObject<Item> HELPER_HELM = makeSet("set_helm");
                private static RegistryObject<Item> makeSet(String id) {
                    return registerArmor(id, () -> new Item(ARMOR_PROPS));
                }
                private static RegistryObject<Item> registerArmor(String id, Supplier<Item> sup) {
                    if (id == null) return null;
                    RegistryObject<Item> reg = ITEMS.register(id, sup);
                    return reg;
                }
            }
            """.trimIndent()
        )
        // Negative: existing BuildCreativeModeTabContentsEvent listener must NOT be duplicated
        srcRoot.resolve("ExistingListener.java").writeText(
            """
            package demo;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public class ExistingListener {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static void init() {
                    ITEMS.register("already_listened", () -> new Item(new Item.Properties().tab(DemoMod.TAB_A)));
                }
                public static void onBuildCreative(BuildCreativeModeTabContentsEvent event) {}
            }
            """.trimIndent()
        )
        // Negative: parameter-dependent tab expression must NOT be guessed
        srcRoot.resolve("ParamTab.java").writeText(
            """
            package demo;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public class ParamTab {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static void registerWithParam(String id, CreativeModeTab tabParam) {
                    ITEMS.register(id, () -> new Item(new Item.Properties().tab(tabParam)));
                }
            }
            """.trimIndent()
        )

        val engineCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, engineCtx)
        val sdkCtx = Forge1192SdkContext(sdkPair)
        val result = Forge1192ToForge1201TypedApiPass(sdkCtx).apply(modDir)
        assertTrue(result.errors.isEmpty(), result.errors.toString())

        val regText = srcRoot.resolve("Registries.java").readText()
        assertTrue("MODPORTER_TAB_ITEMS_0" in regText, regText)
        assertTrue("MODPORTER_TAB_ITEMS_1" in regText, regText)
        assertTrue("Registries.getTabA()" in regText, regText)
        assertTrue("modporterTrackTabItem(MODPORTER_TAB_ITEMS_0, ITEMS.register(k + \"_local\"" in regText, regText)
        assertTrue("modporterTrackTabItem(MODPORTER_TAB_ITEMS_1, ITEMS.register(k + \"_put\"" in regText, regText)
        assertFalse("modporterTrackTabItem" in regText.lines().first { "\"_ungrouped\"" in it }, regText)
        assertFalse("modporterTrackTabItem" in regText.lines().first { "BLOCKS.register" in it }, regText)
        assertTrue("modporterTrack_addItem_2" in regText, regText)
        assertTrue("public static <T extends Item> void addItem(String name, Supplier<T> sup)" in regText, regText)
        assertTrue(regText.indexOf("MODPORTER_TAB_ITEMS_0") < regText.indexOf("public static void registerLocalAndPut"), regText)

        val spawnsText = srcRoot.resolve("ModSpawns.java").readText()
        assertTrue("modporterTrackTabItem(MODPORTER_TAB_ITEMS_0, SPAWN_EGGS.register" in spawnsText, spawnsText)
        assertTrue("DemoMod.TAB_A" in spawnsText, spawnsText)

        val contentText = srcRoot.resolve("ModContent.java").readText()
        assertFalse(".tab(" in contentText, contentText)
        assertTrue("Registries.modporterTrack_addItem_2(MODPORTER_TAB_ITEMS_1, \"helper_item\"" in contentText, contentText)
        assertTrue("Registries.modporterTrack_addItem_2(MODPORTER_TAB_ITEMS_0, \"direct_fwd_item\"" in contentText, contentText)
        assertTrue("Registries.addItem(\"ungrouped_fwd_item\"" in contentText, contentText)
        assertTrue("Registries.addItem(\"cond_fwd_item\"" in contentText, contentText)
        assertTrue("Registries.addItem(\"conflicting_item\"" in contentText, contentText)
        assertTrue("MyFakeHelper.addItem(\"fake_item\"" in contentText, contentText)
        assertTrue("event.getTab() == Registries.getTabA()" in contentText || "event.getTab() == demo.Registries.getTabA()" in contentText, contentText)
        assertTrue("event.getTab() == DemoMod.TAB_B" in contentText || "event.getTab() == demo.DemoMod.TAB_B" in contentText, contentText)

        val fakeText = srcRoot.resolve("MyFakeHelper.java").readText()
        assertFalse("modporterTrack" in fakeText, fakeText)

        val armorText = srcRoot.resolve("ModArmor.java").readText()
        assertTrue(armorText.indexOf("MODPORTER_TAB_ITEMS_0") < armorText.indexOf("HELPER_HELM"), armorText)
        assertTrue("event.accept(STATIC_HELM);" in armorText, armorText)
        assertFalse("modporterTrackTabItem(MODPORTER_TAB_ITEMS_0, registerArmor(\"static_helm\"" in armorText, armorText)
        assertTrue("modporterTrackTabItem(MODPORTER_TAB_ITEMS_0, registerArmor(id" in armorText, armorText)
        assertEquals(1, Regex("""event\.getTab\(\)\s*==\s*""").findAll(armorText).count(), armorText)

        val existingText = srcRoot.resolve("ExistingListener.java").readText()
        assertFalse("addCreativeTabContents" in existingText, existingText)
        assertFalse("MODPORTER_TAB_ITEMS_" in existingText, existingText)
        assertEquals(1, Regex("""BuildCreativeModeTabContentsEvent\s+\w+""").findAll(existingText).count(), existingText)

        val paramText = srcRoot.resolve("ParamTab.java").readText()
        assertFalse("addCreativeTabContents" in paramText, paramText)
        assertFalse("MODPORTER_TAB_ITEMS_" in paramText, paramText)

        val modText = srcRoot.resolve("DemoMod.java").readText()
        assertTrue("demo.Registries::addCreativeTabContents" in modText, modText)
        assertTrue("demo.ModSpawns::addCreativeTabContents" in modText, modText)
        assertTrue("demo.ModContent::addCreativeTabContents" in modText, modText)
        assertTrue("demo.ModArmor::addCreativeTabContents" in modText, modText)
        assertFalse("ExistingListener::addCreativeTabContents" in modText, modText)
        assertFalse("ParamTab::addCreativeTabContents" in modText, modText)
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

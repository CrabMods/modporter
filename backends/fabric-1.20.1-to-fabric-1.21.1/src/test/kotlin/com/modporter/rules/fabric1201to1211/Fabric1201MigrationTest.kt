package com.modporter.rules.fabric1201to1211

import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1201MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun applyTypedAndValidate(project: Path, sdk: Fabric1201SdkContext): PassResult {
        val typed = Fabric1201TypedApiPass(sdk).apply(project)
        val validation = Fabric1201ResourceAndValidationPass(sdk).apply(project)
        if (typed.errorCount == 0) assertEquals(0, validation.errorCount, validation.refusals.toString())
        return typed
    }

    private fun writeSyntheticProject(
        root: Path,
        javaFiles: Map<String, String>,
        buildGradleExtra: String = "",
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraResources: Map<String, String> = emptyMap(),
    ) {
        val javaDir = root.resolve("java/com/synth/demo")
        val resDir = root.resolve("resources")
        Files.createDirectories(javaDir)
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.20.1
            yarn_mappings=1.20.1+build.10
            loader_version=0.16.10
            fabric_version=0.92.6+1.20.1
            archives_base_name=synth-demo
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.8-SNAPSHOT'
            }
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
            archivesBaseName = project.archives_base_name
            sourceSets.main.java.srcDirs += 'java'
            sourceSets.main.resources.srcDirs += 'resources'
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappingsLine
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.release = 17
            }
            $buildGradleExtra
            """.trimIndent() + "\n"
        )
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "synthdemo",
              "version": "1.0.0",
              "mixins": ["synthdemo.mixins.json"],
              "depends": { "fabricloader": ">=0.14.21", "fabric-api": "*" }
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("synthdemo.mixins.json").writeText(
            """
            {
              "required": true,
              "package": "com.synth.demo.mixin",
              "compatibilityLevel": "JAVA_17",
              "mixins": ["DemoPlayerManagerMixin"],
              "client": ["DemoItemStackMixin", "DemoJeiMixin"]
            }
            """.trimIndent() + "\n"
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
        for ((rel, body) in extraResources) {
            val target = resDir.resolve(rel)
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    @Test
    fun `upgrades only the proven Groovy JavaCompile binding and refuses other consumers atomically`() {
        val template = """
            def targetJavaVersion = 17
            tasks.withType(JavaCompile).configureEach {
                if (targetJavaVersion >= 10 || JavaVersion.current().isJava10Compatible()) {
                    it.options.release.set(targetJavaVersion)
                }
            }
            java {
                def javaVersion = JavaVersion.toVersion(targetJavaVersion)
                if (JavaVersion.current() < javaVersion) {
                    toolchain.languageVersion = JavaLanguageVersion.of(targetJavaVersion)
                }
            }
        """.trimIndent()
        val sdk = Fabric1201SdkContext()
        val pass = Fabric1201GradleBuildPass(sdk)
        val good = tempDir.resolve("template")
        writeSyntheticProject(good, emptyMap(), template)
        val build = good.resolve("build.gradle")
        assertEquals(0, pass.apply(good).errorCount)
        assertTrue(build.readText().contains("def targetJavaVersion = 17"))
        assertEquals(0, Fabric1201ResourceAndValidationPass(sdk).apply(good).errorCount)
        assertTrue(build.readText().contains("def targetJavaVersion = 21"))
        assertTrue(build.readText().contains("it.options.release.set(targetJavaVersion)"))

        for ((index, extra) in listOf(
            "println targetJavaVersion", "def targetJavaVersion = 17", "targetJavaVersion = 8",
            "def label = \"version-${'$'}targetJavaVersion\"",
        ).withIndex()) {
            val bad = tempDir.resolve("ambiguous-$index")
            writeSyntheticProject(bad, emptyMap(), "$template\n$extra")
            val inputs = listOf("build.gradle", "gradle.properties", "gradle/wrapper/gradle-wrapper.properties")
                .associateWith { bad.resolve(it).readText() }
            val result = pass.apply(bad)
            assertTrue(result.refusals.any { it.ruleId == "fabric.h1.java-release" })
            inputs.forEach { (name, before) -> assertEquals(before, bad.resolve(name).readText()) }
        }
    }

    @Test
    fun rejectsDerivedToolchainConsumers() {
        val template = """
            def targetJavaVersion = 17
            tasks.withType(JavaCompile).configureEach {
                it.options.release.set(targetJavaVersion)
            }
            java {
                def javaVersion = JavaVersion.toVersion(targetJavaVersion)
                EXTRA
                if (JavaVersion.current() < javaVersion) {
                    toolchain.languageVersion = JavaLanguageVersion.of(targetJavaVersion)
                }
            }
        """.trimIndent()
        for ((index, extra) in listOf("project.version = javaVersion.toString()",
            "def another = javaVersion", "javaVersion = JavaVersion.current()",
            "println \"${'$'}javaVersion\"", "if (true) { println javaVersion }").withIndex()) {
            val project = tempDir.resolve("derived-$index")
            writeSyntheticProject(project, emptyMap(), template.replace("EXTRA", extra))
            val sdk = Fabric1201SdkContext()
            val build = project.resolve("build.gradle")
            val original = build.readText()
            val result = Fabric1201GradleBuildPass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == "fabric.h1.java-release" }, extra)
            Fabric1201ResourceAndValidationPass(sdk).apply(project)
            assertEquals(original, build.readText())
        }
    }

    @Test
    fun refusesUnknownOrExcludedMinecraftRequirementsAfterStaging() {
        for ((index, requirement) in listOf(
            "\"${'$'}{missing}\"", "\"${'$'}{bad_range}\"", "\">=1.19.4 <1.21-rc.1\"",
            "\">=1.22\"", "[\"1.16.5\", \"1.19.4\"]", "[\"1.20.x\", \"dynamic\"]", "[]", "false",
        ).withIndex()) {
            val project = tempDir.resolve("refused-$index")
            writeSyntheticProject(project, mapOf("Demo.java" to
                "class Demo { Object id = new net.minecraft.util.Identifier(\"foo\", \"bar\"); }"))
            val metadata = project.resolve("resources/fabric.mod.json")
            metadata.writeText("""{"schemaVersion":1,"id":"demo","version":"1","depends":{"minecraft":$requirement}}""")
            val props = project.resolve("gradle.properties")
            props.writeText(props.readText() + "bad_range=>=1.19.4 <1.21-rc.1\n")
            val sdk = Fabric1201SdkContext()
            val build = project.resolve("build.gradle")
            val source = project.resolve("java/Demo.java")
            val originals = listOf(build, source, metadata, props).associateWith { it.readText() }
            assertEquals(0, Fabric1201GradleBuildPass(sdk).apply(project).errorCount)
            assertEquals(0, Fabric1201TypedApiPass(sdk).apply(project).errorCount)
            for (file in listOf(build, source)) {
                assertTrue(sdk.staging(project).readText(file) != originals[file])
                assertEquals(originals[file], file.readText())
            }
            val result = Fabric1201ResourceAndValidationPass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == "fabric.h1.fabric-mod-json" }, requirement)
            originals.forEach { (file, before) -> assertEquals(before, file.readText()) }
        }
    }

    @Test
    fun preservesProvenTargetAlternativeWithoutCollapsingTheOr() {
        val project = tempDir.resolve("compatible")
        writeSyntheticProject(project, emptyMap())
        val metadata = project.resolve("resources/fabric.mod.json")
        val original = """{"schemaVersion":1,"id":"demo","version":"1","depends":{"minecraft":["1.20.x",">=1.21 <=1.21.1"]}}"""
        metadata.writeText(original)
        assertEquals(0, Fabric1201ResourceAndValidationPass(Fabric1201SdkContext()).apply(project).errorCount)
        assertEquals(original, metadata.readText())
    }

    @Test
    fun `retargets bounded Minecraft predicates in literal and expanded Fabric dependencies`() {
        val proj = tempDir.resolve("bounded")
        writeSyntheticProject(proj, emptyMap())
        val metadata = proj.resolve("resources/fabric.mod.json")
        metadata.writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"minecraft":[">=1.19.3 <=1.20.4","1.19.4"]}}"""
        )
        val sub = proj.resolve("src/main/resources/fabric.mod.json")
        Files.createDirectories(sub.parent)
        sub.writeText(
            """{"schemaVersion":1,"id":"sample","version":"1.0.0","depends":{"minecraft":"${'$'}{mc_range}"}}"""
        )
        val props = proj.resolve("gradle.properties")
        props.writeText(props.readText() + "mc_range=>1.19 <1.21\nother=>1.19 <1.21\n")
        val ctx = Fabric1201SdkContext(null)
        assertEquals(0, Fabric1201GradleBuildPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric1201TypedApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric1201ResourceAndValidationPass(ctx).apply(proj).errorCount)
        assertTrue(props.readText().contains("mc_range=~1.21.1\nother=>1.19 <1.21"))
        assertTrue(metadata.readText().contains("\"minecraft\": \"~1.21.1\""))
    }

    @Test
    fun `bounded predicate proof checks both endpoints and never guesses dynamic versions`() {
        for (range in listOf(">=1.20.1 <=1.20.1", ">1.20 <1.20.2", ">=1.19.4 <1.21.1")) {
            assertTrue(Fabric1201ProjectLayout.is120LockedMinecraftRange(range), range)
        }
        for (range in listOf(
            ">1.20.1 <1.21", ">=1.20.2 <1.21", ">=1.19 <1.20.1", ">=1.19 <=1.21.1",
            ">=1.19 <1.21.2", ">=1.19", ">=1.19.0 <1.21-rc.1", ">=1.19 <1.20.x",
            ">=1.19 <1.20.99999999999", ">=1.19 <1.20.5 || 1.21.1", "${'$'}{range}",
        )) {
            assertFalse(Fabric1201ProjectLayout.is120LockedMinecraftRange(range), range)
        }
    }

    @Test
    fun `migrates custom srcDirs, Identifier, FoodComponent saturation inverse, TooltipType TAIL, DebugHud, JEI dual overload, and Mixin descriptors`() {
        val proj = tempDir.resolve("match-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoFood.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.client.item.TooltipContext;
                    import net.minecraft.entity.effect.StatusEffectCategory;
                    import net.minecraft.entity.effect.StatusEffectInstance;
                    import net.minecraft.item.FoodComponent;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.text.TextContent;
                    import net.minecraft.util.Identifier;
                    import com.mojang.datafixers.util.Pair;
                    public class DemoFood {
                        public static final Identifier CHANNEL = new Identifier("synthdemo", "sync");
                        public static final Identifier VANILLA = new Identifier("textures/gui/widgets.png");
                        public static float satMod(ItemStack stack) {
                            if (!stack.getItem().isFood()) return 0f;
                            FoodComponent fc = stack.getItem().getFoodComponent();
                            return fc.isAlwaysEdible() ? fc.getSaturationModifier() : fc.getHunger();
                        }
                        public static boolean harmful(ItemStack stack) {
                            for (Pair<StatusEffectInstance, Float> entry : stack.getItem().getFoodComponent().getStatusEffects()) {
                                if (entry.getFirst().getEffectType().getCategory() == StatusEffectCategory.HARMFUL) return true;
                            }
                            return TextContent.EMPTY != null;
                        }
                        public static boolean debugOn(MinecraftClient mc, TooltipContext ctx) {
                            return mc.options.debugEnabled && ctx.isAdvanced();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoItemStackMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.client.item.TooltipContext;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    import java.util.List;
                    @Mixin(ItemStack.class)
                    public class DemoItemStackMixin {
                        @Inject(at = @At("RETURN"), method = "getTooltip(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/client/item/TooltipContext;)Ljava/util/List;")
                        private void onTooltip(PlayerEntity player, TooltipContext context, CallbackInfoReturnable<List> info) {
                            if (context.isAdvanced()) info.getReturnValue();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoPlayerManagerMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.network.ClientConnection;
                    import net.minecraft.server.PlayerManager;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(PlayerManager.class)
                    public class DemoPlayerManagerMixin {
                        @Inject(at = @At("TAIL"), method = "onPlayerConnect")
                        private void onConnect(ClientConnection conn, ServerPlayerEntity player, CallbackInfo info) {}
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoJeiMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.client.item.TooltipData;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.text.StringVisitable;
                    import com.mojang.datafixers.util.Either;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import java.util.List;
                    @Mixin(mezz.jei.fabric.platform.RenderHelper.class)
                    public class DemoJeiMixin {
                        @Inject(at = @At("HEAD"), method = "renderTooltip", require = 0)
                        private void hook(DrawContext ctx, List<Either<StringVisitable, TooltipData>> els, int x, int y, TextRenderer font, ItemStack stack, CallbackInfo info) {}
                    }
                """.trimIndent(),
                "com/synth/demo/net/DemoSync.java" to """
                    package com.synth.demo.net;
                    import io.netty.buffer.Unpooled;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.Identifier;
                    public class DemoSync {
                        public static final Identifier VAL_SYNC = new Identifier("synthdemo", "val_sync");
                        private static CustomPayloadS2CPacket make(Identifier id, float v) {
                            PacketByteBuf b = new PacketByteBuf(Unpooled.buffer());
                            b.writeFloat(v);
                            return new CustomPayloadS2CPacket(id, b);
                        }
                        public static void send(ServerPlayerEntity p, float v) {
                            p.networkHandler.sendPacket(make(VAL_SYNC, v));
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/net/DemoClientSync.java" to """
                    package com.synth.demo.net;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    public class DemoClientSync {
                        public static void init() {
                            ClientPlayNetworking.registerGlobalReceiver(DemoSync.VAL_SYNC, (mc, h, pktBuf, sender) -> {
                                float x = pktBuf.readFloat();
                                mc.execute(() -> {
                                    if (mc.player != null) mc.player.getHungerManager().setExhaustion(x);
                                });
                            });
                        }
                    }
                """.trimIndent(),
            )
        )

        val ctx = Fabric1201SdkContext(null)
        val r1: PassResult = Fabric1201GradleBuildPass(ctx).apply(proj)
        val r2: PassResult = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3: PassResult = Fabric1201ResourceAndValidationPass(ctx).apply(proj)

        assertEquals(0, r1.errorCount, "Gradle pass errors: ${r1.refusals}")
        assertEquals(0, r2.errorCount, "Typed API pass errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource/validation pass errors: ${r3.refusals}")

        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("net.fabricmc.fabric-loom-remap"))
        assertTrue(build.contains("java.sourceCompatibility = JavaVersion.VERSION_21"))
        assertTrue(build.contains("java.targetCompatibility = JavaVersion.VERSION_21"))
        assertTrue(build.contains("base { archivesName ="))
        assertTrue(build.contains("useLegacyMixinAp.set(true)"))
        assertTrue(build.contains("defaultRefmapName.set(\"synth-demo-refmap.json\")"))
        assertTrue(proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText().contains("gradle-9.7.0-bin.zip"))

        val food = proj.resolve("java/com/synth/demo/DemoFood.java").readText()
        assertTrue(food.contains("Identifier.of(\"synthdemo\", \"sync\")"))
        assertTrue(food.contains("Identifier.ofVanilla(\"textures/gui/widgets.png\")"))
        assertTrue(food.contains("stack.contains(DataComponentTypes.FOOD)"))
        assertTrue(food.contains("stack.get(DataComponentTypes.FOOD)"))
        assertTrue(food.contains("canAlwaysEat()"))
        assertTrue(food.contains("fc.nutrition()"))
        assertTrue(food.contains("fc.saturation() / (fc.nutrition() * 2.0f)"))
        assertTrue(food.contains("FoodComponent.StatusEffectEntry"))
        assertTrue(food.contains(".getEffectType().value().getCategory()"))
        assertTrue(food.contains("PlainTextContent.EMPTY"))
        assertTrue(food.contains("mc.getDebugHud().shouldShowDebugHud()"))
        assertTrue(food.contains("TooltipType ctx"))

        val itemMixin = proj.resolve("java/com/synth/demo/mixin/DemoItemStackMixin.java").readText()
        assertTrue(itemMixin.contains("@At(\"TAIL\")"), "Must inject at TAIL due to immutable List.of() early return")
        assertTrue(itemMixin.contains("Item\$TooltipContext"))
        assertTrue(itemMixin.contains("TooltipType context"))
        assertTrue(itemMixin.contains("context.isAdvanced()"))

        val pmMixin = proj.resolve("java/com/synth/demo/mixin/DemoPlayerManagerMixin.java").readText()
        assertTrue(pmMixin.contains("ConnectedClientData"))

        val jeiMixin = proj.resolve("java/com/synth/demo/mixin/DemoJeiMixin.java").readText()
        assertTrue(jeiMixin.contains("TooltipPositioner"))
        assertTrue(jeiMixin.contains("hookPositioned"))
        assertTrue(jeiMixin.contains("require = 0"))

        val sync = proj.resolve("java/com/synth/demo/net/DemoSync.java").readText()
        assertTrue(sync.contains("ServerPlayNetworking.send(p, new ValSyncPayload(v))"))
        val clientSync = proj.resolve("java/com/synth/demo/net/DemoClientSync.java").readText()
        assertTrue(clientSync.contains("ValSyncPayload.ID"))
        assertTrue(clientSync.contains("float x = payload.value()"))
        assertTrue(clientSync.contains("context.client().execute"))
        assertTrue(proj.resolve("java/com/synth/demo/net/ValSyncPayload.java").readText().contains("PacketCodecs.FLOAT"))
        assertTrue(proj.resolve("java/com/synth/demo/net/ModPorterPayloadInit.java").readText().contains("PayloadTypeRegistry.playS2C().register"))

        val mixinJson = proj.resolve("resources/synthdemo.mixins.json").readText()
        assertTrue(mixinJson.contains("\"JAVA_21\""))
        val fmj = proj.resolve("resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("com.synth.demo.net.ModPorterPayloadInit"))
    }

    @Test
    fun `rejects non-float CustomPayloadS2CPacket and complex getSaturationModifier receiver`() {
        val proj = tempDir.resolve("reject-semantic")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/BadSync.java" to """
                    package com.synth.demo;
                    import io.netty.buffer.Unpooled;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
                    import net.minecraft.util.Identifier;
                    public class BadSync {
                        public static final Identifier BAD = new Identifier("synthdemo", "bad");
                        public static CustomPayloadS2CPacket make(Identifier id, int a, String b) {
                            PacketByteBuf buf = new PacketByteBuf(Unpooled.buffer());
                            buf.writeInt(a);
                            buf.writeString(b);
                            return new CustomPayloadS2CPacket(id, buf);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ComplexFood.java" to """
                    package com.synth.demo;
                    import net.minecraft.item.FoodComponent;
                    import net.minecraft.item.ItemStack;
                    public class ComplexFood {
                        public static float bad(ItemStack stack) {
                            return stack.getItem().getFoodComponent().getSaturationModifier();
                        }
                    }
                """.trimIndent(),
            )
        )
        val ctx = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(ctx).apply(proj)
        assertTrue(r.refusals.any { it.ruleId == "fabric.h1.custom-payload" }, "Expected custom-payload refusal")
        assertTrue(r.refusals.any { it.ruleId == "fabric.h1.food-component" }, "Expected complex receiver refusal")
    }

    @Test
    fun `merges generated gui_json atlas sources without clobbering existing entries`() {
        val proj = tempDir.resolve("merge-atlas")
        writeSyntheticProject(
            proj,
            emptyMap(),
            extraResources = mapOf(
                "assets/minecraft/atlases/gui.json" to """
                    {
                      "sources": [
                        { "type": "minecraft:single", "resource": "synthdemo:custom" }
                      ]
                    }
                """.trimIndent() + "\n"
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        ctx.recordGeneratedResource(
            proj.toAbsolutePath().normalize(),
            Fabric1201SdkContext.GeneratedResource(
                relPath = "assets/minecraft/atlases/gui.json",
                content = """{"sources":[{"type":"synthdemo:modporter_legacy_hud_atlas"}]}""",
                description = "Merge AtlasSource",
                ruleId = "fabric.h1.hud-atlas-bridge",
                atlasSourceType = "synthdemo:modporter_legacy_hud_atlas",
            )
        )
        val r = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r.errorCount)
        val merged = proj.resolve("resources/assets/minecraft/atlases/gui.json").readText()
        assertTrue(merged.contains("synthdemo:custom"), "Existing atlas entry must be preserved")
        assertTrue(merged.contains("synthdemo:modporter_legacy_hud_atlas"), "New atlas entry must be appended")
    }

    @Test
    fun `rejects official Mojang-mapped Fabric 1_20_1 project cleanly`() {
        val proj = tempDir.resolve("reject-official")
        writeSyntheticProject(
            proj,
            emptyMap(),
            mappingsLine = "mappings loom.officialMojangMappings()",
        )
        val ctx = Fabric1201SdkContext(null)
        val r = Fabric1201GradleBuildPass(ctx).apply(proj)
        assertTrue(r.refusals.isNotEmpty(), "Expected refusal on official mappings")
    }

    @Test
    fun `leaves unrelated Identifier-like custom class untouched`() {
        val proj = tempDir.resolve("unrelated-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/LocalId.java" to """
                    package com.synth.demo;
                    public class LocalId {
                        public static class Identifier { public Identifier(String a, String b) {} }
                        public static Identifier make() { return new Identifier("a", "b"); }
                    }
                """.trimIndent()
            )
        )
        val ctx = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(ctx).apply(proj)
        assertEquals(0, r.errorCount)
        val text = proj.resolve("java/com/synth/demo/LocalId.java").readText()
        assertFalse(text.contains("Identifier.of("))
    }

    @Test
    fun `preserves unrelated user methods maps strings comments and non-MC food receivers`() {
        val proj = tempDir.resolve("unrelated-symbols-guard")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/UnrelatedSymbolsGuard.java" to """
                    package com.synth.demo;
                    import java.util.Map;
                    import net.minecraft.item.FoodComponent;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.Identifier;
                    public class UnrelatedSymbolsGuard {
                        public static final Identifier ID = new Identifier("example", "guard");
                        // getText()
                        public String getWorld() {
                            return "getWorld(";
                        }
                        public String resolveLabel(Map<String, String> labels) {
                            return labels.getOrDefault("key", "getText()");
                        }
                        public static class OtherFood {
                            public boolean isAlwaysEdible() { return true; }
                            public int getHunger() { return 1; }
                            public float getSaturationModifier() { return 0.5f; }
                            public Object getStatusEffects() { return null; }
                        }
                        public float unrelatedFood(OtherFood otherObj) {
                            return otherObj.isAlwaysEdible() && otherObj.getStatusEffects() != null
                                ? otherObj.getSaturationModifier()
                                : otherObj.getHunger();
                        }
                        public float realFood(ItemStack stack) {
                            FoodComponent fc = stack.getItem().getFoodComponent();
                            return fc.isAlwaysEdible() ? fc.getSaturationModifier() : fc.getHunger();
                        }
                    }
                """.trimIndent(),
            )
        )
        val ctx = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(ctx).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected refusals: ${r.refusals}")
        val text = ctx.staging(proj).readText(proj.resolve("java/com/synth/demo/UnrelatedSymbolsGuard.java"))
        assertTrue(text.contains("Identifier.of(\"example\", \"guard\")"))
        assertTrue(text.contains("// getText()"))
        assertTrue(text.contains("public String getWorld()"))
        assertTrue(text.contains("return \"getWorld(\";"))
        assertTrue(text.contains("labels.getOrDefault(\"key\", \"getText()\")"))
        assertTrue(text.contains("otherObj.isAlwaysEdible()"), "Non-FoodComponent isAlwaysEdible() must be untouched: $text")
        assertTrue(text.contains("otherObj.getStatusEffects()"), "Non-FoodComponent getStatusEffects() must be untouched: $text")
        assertTrue(text.contains("otherObj.getSaturationModifier()"), "Non-FoodComponent getSaturationModifier() must be untouched: $text")
        assertTrue(text.contains("otherObj.getHunger()"), "Non-FoodComponent getHunger() must be untouched: $text")
        assertTrue(text.contains("fc.canAlwaysEat()"), "Real FoodComponent isAlwaysEdible() must migrate: $text")
        assertTrue(text.contains("fc.nutrition()"), "Real FoodComponent getHunger() must migrate: $text")
        assertTrue(text.contains("fc.saturation() / (fc.nutrition() * 2.0f)"), "Real FoodComponent getSaturationModifier() must migrate: $text")
    }

    @Test
    fun `migrates pack_mcmeta pack_format for 1_21_1 and refuses overlays`() {
        val assetsOnly = tempDir.resolve("pack-assets-only")
        writeSyntheticProject(
            assetsOnly,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":1,"description":"Assets pack"}}""",
                "assets/synthdemo/lang/en_us.json" to """{"k":"v"}""",
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val rAssets = Fabric1201ResourceAndValidationPass(ctx).apply(assetsOnly)
        assertEquals(0, rAssets.errorCount, "Unexpected refusals: ${rAssets.refusals}")
        val assetsText = assetsOnly.resolve("resources/pack.mcmeta").readText()
        assertTrue(assetsText.contains("\"pack_format\": 34"), assetsText)
        assertFalse(assetsText.contains("supported_formats"), assetsText)

        val dataOnly = tempDir.resolve("pack-data-only")
        writeSyntheticProject(
            dataOnly,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":15,"supported_formats":{"min_inclusive":12,"max_inclusive":15},"description":"Data pack"}}""",
                "data/synthdemo/tags/items/test.json" to """{"values":[]}""",
            ),
        )
        val rData = Fabric1201ResourceAndValidationPass(ctx).apply(dataOnly)
        assertEquals(0, rData.errorCount, "Unexpected refusals: ${rData.refusals}")
        val dataText = dataOnly.resolve("resources/pack.mcmeta").readText()
        assertTrue(dataText.contains("\"pack_format\": 48"), dataText)
        assertFalse(dataText.contains("supported_formats"), dataText)

        val both = tempDir.resolve("pack-both")
        writeSyntheticProject(
            both,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":15,"description":"Combined pack"}}""",
                "assets/synthdemo/lang/en_us.json" to """{"k":"v"}""",
                "data/synthdemo/tags/items/test.json" to """{"values":[]}""",
            ),
        )
        val rBoth = Fabric1201ResourceAndValidationPass(ctx).apply(both)
        assertEquals(0, rBoth.errorCount, "Unexpected refusals: ${rBoth.refusals}")
        val bothText = both.resolve("resources/pack.mcmeta").readText()
        assertTrue(bothText.contains("\"pack_format\": 48"), bothText)
        assertTrue(bothText.contains("\"min_inclusive\": 34"), bothText)
        assertTrue(bothText.contains("\"max_inclusive\": 48"), bothText)

        val withOverlays = tempDir.resolve("pack-overlays")
        writeSyntheticProject(
            withOverlays,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":15,"description":"Overlay pack"},"overlays":{"entries":[]}}""",
            ),
        )
        val rOverlay = Fabric1201ResourceAndValidationPass(ctx).apply(withOverlays)
        assertTrue(rOverlay.refusals.any { it.ruleId == "fabric.h1.pack-mcmeta" }, "Expected refusal for overlays")

        val badJson = tempDir.resolve("pack-invalid-json")
        writeSyntheticProject(
            badJson,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to "{not valid json",
            ),
        )
        val rBad = Fabric1201ResourceAndValidationPass(ctx).apply(badJson)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.pack-mcmeta" }, "Expected refusal for invalid JSON")
    }

    @Test
    fun `handles unimported qualified MC refs and protects nested local type-param shadowed types`() {
        val proj = tempDir.resolve("fqn-and-shadowing")
        writeSyntheticProject(
            proj,
            mapOf(
                "controls/QualifiedIdentifierControl.java" to """
                    package controls;
                    public class QualifiedIdentifierControl {
                        // new net.minecraft.util.Identifier("comment:ignored")
                        public net.minecraft.util.Identifier createQualified() {
                            return new net.minecraft.util.Identifier("abc:xyz");
                        }
                        public net.minecraft.util.Identifier createQualifiedPair() {
                            return new net.minecraft.util.Identifier("abc", "xyz");
                        }
                        public String literalGuard() {
                            return "new net.minecraft.util.Identifier(\"abc:xyz\")";
                        }
                        public Object emptyTextContent() {
                            return net.minecraft.text.TextContent.EMPTY;
                        }
                        public boolean checkTooltipContext(net.minecraft.client.item.TooltipContext ctx) {
                            return ctx.isAdvanced();
                        }
                        public net.minecraft.client.item.TooltipData passTooltipData(net.minecraft.client.item.TooltipData data) {
                            return data;
                        }
                        public net.minecraft.item.FoodComponent passFood(net.minecraft.item.FoodComponent fc) {
                            return fc;
                        }
                    }
                """.trimIndent(),
                "controls/ShadowedIdentifierControl.java" to """
                    package controls;
                    import net.minecraft.client.item.TooltipContext;
                    import net.minecraft.item.FoodComponent;
                    import net.minecraft.util.Identifier;
                    public class ShadowedIdentifierControl {
                        // new Identifier("comment:ignored")
                        static class Identifier {
                            final String raw;
                            Identifier(String s) { this.raw = s; }
                        }
                        static class TooltipContext { boolean isAdvanced() { return true; } }
                        static class FoodComponent {
                            boolean isAlwaysEdible() { return true; }
                            int getHunger() { return 4; }
                        }
                        static class TooltipType {}
                        public Identifier newUserIdentifier() {
                            return new Identifier("abc:xyz");
                        }
                        public boolean useShadowedTooltipContext(TooltipContext ctx) {
                            return ctx.isAdvanced();
                        }
                        public int useShadowedFood(FoodComponent fc) {
                            return fc.isAlwaysEdible() ? fc.getHunger() : 0;
                        }
                        public net.minecraft.util.Identifier newRealMcIdentifier() {
                            return new net.minecraft.util.Identifier("abc:xyz");
                        }
                        public net.minecraft.client.item.TooltipContext targetCollision(net.minecraft.client.item.TooltipContext ctx) {
                            return ctx;
                        }
                        public Object localClassShadow() {
                            class Identifier {
                                Identifier(String s) {}
                            }
                            return new Identifier("local:id");
                        }
                        public <Identifier> Identifier typeParamShadow(Identifier v) {
                            return v;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r1 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r2 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r1.errorCount, "Unexpected typed API refusals: ${r1.refusals}")
        assertEquals(0, r2.errorCount, "Unexpected validation refusals: ${r2.refusals}")

        val qText = proj.resolve("java/controls/QualifiedIdentifierControl.java").readText()
        assertTrue(qText.contains("// new net.minecraft.util.Identifier(\"comment:ignored\")"), qText)
        assertTrue(qText.contains("return net.minecraft.util.Identifier.of(\"abc:xyz\");"), qText)
        assertTrue(qText.contains("return net.minecraft.util.Identifier.of(\"abc\", \"xyz\");"), qText)
        assertTrue(qText.contains("return \"new net.minecraft.util.Identifier(\\\"abc:xyz\\\")\";"), qText)
        assertTrue(qText.contains("return net.minecraft.text.PlainTextContent.EMPTY;"), qText)
        assertTrue(qText.contains("net.minecraft.item.tooltip.TooltipType ctx"), qText)
        assertTrue(qText.contains("net.minecraft.item.tooltip.TooltipData passTooltipData(net.minecraft.item.tooltip.TooltipData data)"), qText)
        assertTrue(qText.contains("net.minecraft.component.type.FoodComponent passFood(net.minecraft.component.type.FoodComponent fc)"), qText)

        val sText = proj.resolve("java/controls/ShadowedIdentifierControl.java").readText()
        assertTrue(sText.contains("// new Identifier(\"comment:ignored\")"), sText)
        assertTrue(sText.contains("static class Identifier {"), sText)
        assertTrue(sText.contains("static class TooltipContext {"), sText)
        assertTrue(sText.contains("static class FoodComponent {"), sText)
        assertTrue(sText.contains("return new Identifier(\"abc:xyz\");"), sText)
        assertTrue(sText.contains("return fc.isAlwaysEdible() ? fc.getHunger() : 0;"), sText)
        assertTrue(sText.contains("return net.minecraft.util.Identifier.of(\"abc:xyz\");"), sText)
        assertTrue(sText.contains("net.minecraft.item.tooltip.TooltipType targetCollision(net.minecraft.item.tooltip.TooltipType ctx)"), sText)
        assertTrue(sText.contains("return new Identifier(\"local:id\");"), sText)
        assertTrue(sText.contains("public <Identifier> Identifier typeParamShadow(Identifier v)"), sText)
        assertFalse(sText.replace("net.minecraft.util.Identifier.of(\"abc:xyz\")", "").contains("Identifier.of("), sText)
    }

    @Test
    fun `guards optional mixin config only when owning optional mod is uniquely proven in target SDK`() {
        val proj = tempDir.resolve("opt-mixin-guard")
        val lockDir = tempDir.resolve("sdk-lock-test").also { java.nio.file.Files.createDirectories(it) }
        val optJar = lockDir.resolve("fake-opt-mod.jar")
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(optJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("fabric.mod.json"))
            jos.write("""{"schemaVersion":1,"id":"sampleopt","version":"1.0.0"}""".toByteArray())
            jos.closeEntry()
            jos.putNextEntry(java.util.jar.JarEntry("com/example/opt/TargetApi.class"))
            jos.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            jos.closeEntry()
        }
        val srcJar = lockDir.resolve("source.jar")
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/MANIFEST.MF"))
            jos.write("Manifest-Version: 1.0\nX-Role: source\n".toByteArray())
            jos.closeEntry()
        }
        val tgtJar = lockDir.resolve("target.jar")
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(tgtJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/MANIFEST.MF"))
            jos.write("Manifest-Version: 1.0\nX-Role: target\n".toByteArray())
            jos.closeEntry()
        }
        fun sha256Hex(p: java.nio.file.Path): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(java.nio.file.Files.readAllBytes(p)))
        }
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.20.1-to-fabric-1.21.1",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": [{"path": "fake-opt-mod.jar", "sha256": "${sha256Hex(optJar)}"}]
            }
            """.trimIndent()
        )
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/mixin/OptTargetMixin.java" to """
                    package com.synth.demo.mixin;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(targets = "com.example.opt.TargetApi")
                    public class OptTargetMixin {}
                """.trimIndent(),
                "com/synth/demo/mixin/ExistingPluginMixin.java" to """
                    package com.synth.demo.mixin;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(targets = "com.example.opt.TargetApi")
                    public class ExistingPluginMixin {}
                """.trimIndent(),
                "com/synth/demo/mixin/UnknownOptMixin.java" to """
                    package com.synth.demo.mixin;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(targets = "com.example.missing.NoSuchType")
                    public class UnknownOptMixin {}
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "demo.opt.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["OptTargetMixin"]}""",
                "demo.hasplugin.mixins.json" to """{"required":false,"plugin":"com.synth.demo.CustomPlugin","package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["ExistingPluginMixin"]}""",
                "demo.unknown.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["UnknownOptMixin"]}""",
            ),
        )
        val fmj = proj.resolve("resources/fabric.mod.json")
        fmj.writeText(
            fmj.readText().replace(
                "\"mixins\": [",
                "\"mixins\": [\"demo.opt.mixins.json\",\"demo.hasplugin.mixins.json\",\"demo.unknown.mixins.json\","
            )
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val ctx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val pair = com.modporter.registry.SdkPair.resolve(lockFile, ctx)!!
        val res = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(pair)).apply(proj)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")

        val optCfg = proj.resolve("resources/demo.opt.mixins.json").readText()
        assertTrue(optCfg.contains("\"plugin\": \"com.synth.demo.mixin.DemoOptOptionalMixinPlugin\""), optCfg)
        val pluginFile = proj.resolve("java/com/synth/demo/mixin/DemoOptOptionalMixinPlugin.java")
        assertTrue(java.nio.file.Files.exists(pluginFile))
        val pluginText = pluginFile.readText()
        assertTrue(pluginText.contains("FabricLoader.getInstance().isModLoaded(modId)"), pluginText)
        assertTrue(pluginText.contains("Map.ofEntries("), pluginText)
        assertTrue(pluginText.contains("Map.entry(\"com.synth.demo.mixin.OptTargetMixin\", \"sampleopt\")"), pluginText)

        // Negative: existing plugin & unprovable target remain untouched
        val hasPluginCfg = proj.resolve("resources/demo.hasplugin.mixins.json").readText()
        assertTrue(hasPluginCfg.contains("\"com.synth.demo.CustomPlugin\""), hasPluginCfg)
        val unkCfg = proj.resolve("resources/demo.unknown.mixins.json").readText()
        assertFalse(unkCfg.contains("\"plugin\""), unkCfg)
    }

    @Test
    fun `optional mixin guard supports 11 entries compiling with javac and fails closed on mixed unknown multi-owner and collisions`() {
        val proj = tempDir.resolve("opt-mixin-safety-h1")
        val lockDir = tempDir.resolve("sdk-lock-opt-h1").also { java.nio.file.Files.createDirectories(it) }
        fun writeJar(path: Path, entries: Map<String, ByteArray>): Path {
            java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(path)).use { jos ->
                for ((name, bytes) in entries) {
                    jos.putNextEntry(java.util.jar.JarEntry(name))
                    jos.write(bytes)
                    jos.closeEntry()
                }
            }
            return path
        }
        val dummyClass = byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte())
        val srcJar = writeJar(lockDir.resolve("source.jar"), mapOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray()))
        val tgtJar = writeJar(lockDir.resolve("target.jar"), mapOf("net/minecraft/core/CoreType.class" to dummyClass))
        val optAJar = writeJar(
            lockDir.resolve("opt-a.jar"),
            buildMap {
                put("fabric.mod.json", """{"schemaVersion":1,"id":"opta","version":"1.0.0"}""".toByteArray())
                for (i in 0..10) put("com/example/opta/Api$i.class", dummyClass)
                put("com/example/shared/DualOwnedApi.class", dummyClass)
            },
        )
        val optBJar = writeJar(
            lockDir.resolve("opt-b.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"optb","version":"1.0.0"}""".toByteArray(),
                "com/example/optb/ApiB.class" to dummyClass,
                "com/example/shared/DualOwnedApi.class" to dummyClass,
            ),
        )
        fun nestedJarBytes(entries: Map<String, ByteArray>): ByteArray {
            val baos = java.io.ByteArrayOutputStream()
            java.util.jar.JarOutputStream(baos).use { jos ->
                for ((name, bytes) in entries) {
                    jos.putNextEntry(java.util.jar.JarEntry(name))
                    jos.write(bytes)
                    jos.closeEntry()
                }
            }
            return baos.toByteArray()
        }
        val coreJijJar = writeJar(
            lockDir.resolve("fabric-api-0.116.7+1.21.1.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"fabric-api","version":"0.116.7+1.21.1"}""".toByteArray(),
                "META-INF/jars/core-sub.jar" to nestedJarBytes(mapOf("com/example/corejij/CoreSubApi.class" to dummyClass)),
            ),
        )
        val optJijJar = writeJar(
            lockDir.resolve("opt-jij.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"optjij","version":"1.0.0"}""".toByteArray(),
                "META-INF/jars/opt-sub.jar" to nestedJarBytes(mapOf("com/example/optjij/OptSubApi.class" to dummyClass)),
            ),
        )
        fun sha256Hex(p: Path): String =
            java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(p)))
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.20.1-to-fabric-1.21.1",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": [
                {"path": "fabric-api-0.116.7+1.21.1.jar", "sha256": "${sha256Hex(coreJijJar)}"},
                {"path": "opt-a.jar", "sha256": "${sha256Hex(optAJar)}"},
                {"path": "opt-b.jar", "sha256": "${sha256Hex(optBJar)}"},
                {"path": "opt-jij.jar", "sha256": "${sha256Hex(optJijJar)}"}
              ]
            }
            """.trimIndent()
        )
        val javaFiles = buildMap<String, String> {
            for (i in 0..10) {
                put(
                    "com/synth/demo/mixin/ElevenMixin$i.java",
                    """
                    package com.synth.demo.mixin;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(targets = "com.example.opta.Api$i")
                    public class ElevenMixin$i {}
                    """.trimIndent(),
                )
            }
            put("com/synth/demo/mixin/MixedUnknownMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = {\"com.example.opta.Api0\", \"com.example.missing.Unknown\"}) public class MixedUnknownMixin {}")
            put("com/synth/demo/mixin/MixedCoreMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = {\"com.example.opta.Api0\", \"net.minecraft.core.CoreType\"}) public class MixedCoreMixin {}")
            put("com/synth/demo/mixin/MixedUnresolvedClassMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin({com.example.opta.Api0.class, UnresolvedUser.class}) public class MixedUnresolvedClassMixin {}")
            put("com/synth/demo/mixin/UnknownOnlyMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.missing.NoSuchType\") public class UnknownOnlyMixin {}")
            put("com/synth/demo/mixin/DualJarMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.shared.DualOwnedApi\") public class DualJarMixin {}")
            put("com/synth/demo/mixin/TwoOwnersMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = {\"com.example.opta.Api0\", \"com.example.optb.ApiB\"}) public class TwoOwnersMixin {}")
            put("com/synth/demo/mixin/CollideMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.opta.Api0\") public class CollideMixin {}")
            put("com/synth/demo/mixin/DemoCollideOptionalMixinPlugin.java", "package com.synth.demo.mixin; /* USER_SENTINEL_DO_NOT_OVERWRITE */ public class DemoCollideOptionalMixinPlugin {}")
            put("com/synth/demo/mixin/DupAMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.opta.Api0\") public class DupAMixin {}")
            put("com/synth/demo/mixin/DupBMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.optb.ApiB\") public class DupBMixin {}")
        }
        val elevenList = (0..10).joinToString(",") { "\"ElevenMixin$it\"" }
        val posExtraRes = mapOf(
            "demo.eleven.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":[$elevenList]}""",
            "demo.mixunk.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["MixedUnknownMixin"]}""",
            "demo.mixcore.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["MixedCoreMixin"]}""",
            "demo.mixclass.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["MixedUnresolvedClassMixin"]}""",
            "demo.unknown.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["UnknownOnlyMixin"]}""",
            "demo.dualjar.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["DualJarMixin"]}""",
            "demo.twoown.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["TwoOwnersMixin"]}""",
        )
        val collisionExtraRes = mapOf(
            "demo.collide.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["CollideMixin"]}""",
            "dup-mod.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["DupAMixin"]}""",
            "dup_mod.mixins.json" to """{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_17","client":["DupBMixin"]}""",
        )
        writeSyntheticProject(proj, javaFiles, extraResources = posExtraRes)
        val fmj = proj.resolve("resources/fabric.mod.json")
        fmj.writeText(
            fmj.readText().replace(
                "\"mixins\": [",
                "\"mixins\": [${posExtraRes.keys.joinToString(",") { "\"$it\"" }},"
            )
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val ctx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val sdkCtx = Fabric1201SdkContext(com.modporter.registry.SdkPair.resolve(lockFile, ctx)!!)
        assertTrue(sdkCtx.resolveOptionalModOwnership("com/example/corejij/CoreSubApi") is Fabric1201SdkContext.OptionalTargetOwnership.CoreOrNonOptional)
        assertEquals(Fabric1201SdkContext.OptionalTargetOwnership.Unique("optjij"), sdkCtx.resolveOptionalModOwnership("com/example/optjij/OptSubApi"))
        val resPos = Fabric1201ResourceAndValidationPass(sdkCtx).apply(proj)
        assertEquals(0, resPos.errorCount, "Unexpected refusals on non-colliding project: ${resPos.refusals}")

        val elevenCfg = proj.resolve("resources/demo.eleven.mixins.json").readText()
        assertTrue(elevenCfg.contains("\"plugin\": \"com.synth.demo.mixin.DemoElevenOptionalMixinPlugin\""), elevenCfg)
        val elevenPlugin = proj.resolve("java/com/synth/demo/mixin/DemoElevenOptionalMixinPlugin.java")
        assertTrue(java.nio.file.Files.exists(elevenPlugin))
        val elevenSrc = elevenPlugin.readText()
        assertTrue(elevenSrc.contains("Map.ofEntries("), elevenSrc)
        for (i in 0..10) assertTrue(elevenSrc.contains("Map.entry(\"com.synth.demo.mixin.ElevenMixin$i\", \"opta\")"), elevenSrc)

        val stubRoot = tempDir.resolve("javac-stubs-h1")
        val stubOut = tempDir.resolve("javac-out-h1").also { java.nio.file.Files.createDirectories(it) }
        val stubs = mapOf(
            "net/fabricmc/loader/api/FabricLoader.java" to "package net.fabricmc.loader.api; public interface FabricLoader { static FabricLoader getInstance() { return null; } boolean isModLoaded(String id); }",
            "org/objectweb/asm/tree/ClassNode.java" to "package org.objectweb.asm.tree; public class ClassNode {}",
            "org/spongepowered/asm/mixin/extensibility/IMixinInfo.java" to "package org.spongepowered.asm.mixin.extensibility; public interface IMixinInfo {}",
            "org/spongepowered/asm/mixin/extensibility/IMixinConfigPlugin.java" to "package org.spongepowered.asm.mixin.extensibility; import java.util.List; import java.util.Set; import org.objectweb.asm.tree.ClassNode; public interface IMixinConfigPlugin { void onLoad(String p); String getRefMapperConfig(); boolean shouldApplyMixin(String t, String m); void acceptTargets(Set<String> a, Set<String> b); List<String> getMixins(); void preApply(String a, ClassNode b, String c, IMixinInfo d); void postApply(String a, ClassNode b, String c, IMixinInfo d); }",
        )
        val compileInputs = mutableListOf(elevenPlugin.toFile())
        for ((rel, body) in stubs) {
            val f = stubRoot.resolve(rel)
            java.nio.file.Files.createDirectories(f.parent)
            f.writeText(body)
            compileInputs.add(f.toFile())
        }
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()!!
        val diagnostics = javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, java.util.Locale.ENGLISH, java.nio.charset.StandardCharsets.UTF_8).use { fm ->
            val ok = compiler.getTask(null, fm, diagnostics, listOf("-d", stubOut.toString()), null, fm.getJavaFileObjectsFromFiles(compileInputs)).call()
            assertTrue(ok, "Generated 11-entry plugin failed javac: ${diagnostics.diagnostics.joinToString("\n")}")
        }

        for (neg in listOf("demo.mixunk.mixins.json", "demo.mixcore.mixins.json", "demo.mixclass.mixins.json", "demo.unknown.mixins.json", "demo.dualjar.mixins.json", "demo.twoown.mixins.json")) {
            assertFalse(proj.resolve("resources/$neg").readText().contains("\"plugin\""), "$neg must not receive a generated plugin")
        }

        // Separate collision-refusal project: must fail closed with 3 refusals AND leave all files untouched via atomic staging
        val projCollide = tempDir.resolve("optional-mixin-guard-collide")
        writeSyntheticProject(projCollide, javaFiles, extraResources = collisionExtraRes)
        val fmjCol = projCollide.resolve("resources/fabric.mod.json")
        fmjCol.writeText(
            fmjCol.readText().replace(
                "\"mixins\": [",
                "\"mixins\": [${collisionExtraRes.keys.joinToString(",") { "\"$it\"" }},"
            )
        )
        val resCol = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(com.modporter.registry.SdkPair.resolve(lockFile, ctx)!!)).apply(projCollide)
        for (neg in listOf("demo.collide.mixins.json", "dup-mod.mixins.json", "dup_mod.mixins.json")) {
            assertFalse(projCollide.resolve("resources/$neg").readText().contains("\"plugin\""), "$neg must not receive a generated plugin")
        }
        assertTrue(projCollide.resolve("java/com/synth/demo/mixin/DemoCollideOptionalMixinPlugin.java").readText().contains("USER_SENTINEL_DO_NOT_OVERWRITE"))
        assertFalse(java.nio.file.Files.exists(projCollide.resolve("java/com/synth/demo/mixin/DupModOptionalMixinPlugin.java")))
        val collisionRefusals = resCol.refusals.filter { it.ruleId == "fabric.h1.optional-mixin-guard" }
        assertEquals(3, collisionRefusals.size, "Expected 3 collision refusals (demo.collide, dup-mod, dup_mod), got: $collisionRefusals")
    }

    @Test
    fun `migrates splitEnvironmentSourceSets, Screen renderBackground, Element mouseScrolled, and declarative type renames with negative guards`() {
        val proj = tempDir.resolve("wave1-split-gui-types")
        Files.createDirectories(proj.resolve("src/main/java/com/synth/demo"))
        Files.createDirectories(proj.resolve("src/client/java/com/synth/demo/client"))
        Files.createDirectories(proj.resolve("src/main/resources"))
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.20.1
            yarn_mappings=1.20.1+build.10
            loader_version=0.14.21
            fabric_version=0.92.6+1.20.1
            archives_base_name=split-demo
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.2-SNAPSHOT'
            }
            loom {
                splitEnvironmentSourceSets()
            }
            java {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            jar {
                from("LICENSE") {
                    rename { "${'$'}{it}_${'$'}{project.archivesBaseName}" }
                }
            }
            processResources {
                filesMatching("demo.mixins.json") {
                    expand "archivesBaseName": archivesBaseName
                }
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.release = 17
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "splitdemo",
              "version": "1.0.0",
              "depends": {
                "fabricloader": ">=0.14.21",
                "fabric-api": "*",
                "minecraft": "~1.20",
                "java": ">=17"
              }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/java/com/synth/demo/BlockSettings.java").writeText(
            """
            package com.synth.demo;
            import net.minecraft.block.enums.Instrument;
            import net.minecraft.particle.DefaultParticleType;
            public class BlockSettings {
                public Instrument inst = Instrument.BASS;
                public DefaultParticleType particle;
            }
            """.trimIndent()
        )
        proj.resolve("src/main/java/com/synth/demo/ShadowedTypes.java").writeText(
            """
            package com.synth.demo;
            import net.minecraft.block.enums.Instrument;
            import net.minecraft.particle.DefaultParticleType;
            public class ShadowedTypes {
                static class Instrument {}
                static class DefaultParticleType {}
                public Instrument mine;
                public DefaultParticleType mineParticle;
            }
            """.trimIndent()
        )
        proj.resolve("src/client/java/com/synth/demo/client/DemoScreen.java").writeText(
            """
            package com.synth.demo.client;
            import net.minecraft.client.gui.DrawContext;
            import net.minecraft.client.gui.screen.ingame.HandledScreen;
            import net.minecraft.screen.ScreenHandler;
            import net.minecraft.util.Identifier;
            public abstract class DemoScreen extends HandledScreen<ScreenHandler> {
                private static final Identifier TEX = new Identifier("textures/gui/container/generic_54.png");
                @Override
                public void render(DrawContext context, int mouseX, int mouseY, float delta) {
                    this.renderBackground(context);
                    super.render(context, mouseX, mouseY, delta);
                }
                @Override
                public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
                    return super.mouseScrolled(mouseX, mouseY, amount);
                }
            }
            """.trimIndent()
        )
        proj.resolve("src/client/java/com/synth/demo/client/UnrelatedWidget.java").writeText(
            """
            package com.synth.demo.client;
            import net.minecraft.client.gui.DrawContext;
            public class UnrelatedWidget {
                public void renderBackground(DrawContext ctx) {}
                public void render(DrawContext ctx, int x, int y, float d) {
                    this.renderBackground(ctx);
                }
                public boolean mouseScrolled(double x, double y, double amount) {
                    return amount > 0;
                }
            }
            """.trimIndent()
        )

        val ctx = Fabric1201SdkContext(null)
        val r1 = Fabric1201GradleBuildPass(ctx).apply(proj)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r1.errorCount, "Gradle errors: ${r1.refusals}")
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("    sourceCompatibility = JavaVersion.VERSION_21"), build)
        assertTrue(build.contains("    targetCompatibility = JavaVersion.VERSION_21"), build)
        assertTrue(build.contains("project.base.archivesName.get()"), build)
        assertFalse(build.contains("project.archivesBaseName"), build)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \"~1.21.1\""), fmj)
        assertTrue(fmj.contains("\"java\": \">=21\""), fmj)

        val blockSettings = proj.resolve("src/main/java/com/synth/demo/BlockSettings.java").readText()
        assertTrue(blockSettings.contains("import net.minecraft.block.enums.NoteBlockInstrument;"), blockSettings)
        assertTrue(blockSettings.contains("public NoteBlockInstrument inst = NoteBlockInstrument.BASS;"), blockSettings)
        assertTrue(blockSettings.contains("import net.minecraft.particle.SimpleParticleType;"), blockSettings)
        assertTrue(blockSettings.contains("public SimpleParticleType particle;"), blockSettings)

        val shadowed = proj.resolve("src/main/java/com/synth/demo/ShadowedTypes.java").readText()
        assertTrue(shadowed.contains("public Instrument mine;"), shadowed)
        assertTrue(shadowed.contains("public DefaultParticleType mineParticle;"), shadowed)

        val screen = proj.resolve("src/client/java/com/synth/demo/client/DemoScreen.java").readText()
        assertTrue(screen.contains("Identifier.ofVanilla(\"textures/gui/container/generic_54.png\")"), screen)
        assertTrue(screen.contains("this.renderBackground(context, mouseX, mouseY, delta);"), screen)
        assertTrue(screen.contains("mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double amount)"), screen)
        assertTrue(screen.contains("super.mouseScrolled(mouseX, mouseY, horizontalAmount, amount);"), screen)

        val unrelated = proj.resolve("src/client/java/com/synth/demo/client/UnrelatedWidget.java").readText()
        assertTrue(unrelated.contains("this.renderBackground(ctx);"), unrelated)
        assertTrue(unrelated.contains("mouseScrolled(double x, double y, double amount)"), unrelated)
    }

    @Test
    fun `refuses Screen renderBackground outside render(DrawContext, int, int, float)`() {
        val proj = tempDir.resolve("wave1-screen-refusal")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/BadScreen.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.client.gui.screen.Screen;
                    public abstract class BadScreen extends Screen {
                        protected BadScreen() { super(null); }
                        public void customHelper(DrawContext ctx) {
                            this.renderBackground(ctx);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(ctx).apply(proj)
        assertTrue(r.refusals.any { it.ruleId == "fabric.h1.screen-render-background" }, "Expected refusal: ${r.refusals}")
    }

    @Test
    fun `migrates 1_20_1 plural datapack dirs and vanilla recipe schemas while refusing collisions and result_nbt`() {
        val proj = tempDir.resolve("wave1-datapack-recipes")
        writeSyntheticProject(
            proj,
            emptyMap(),
            extraResources = mapOf(
                "data/synthdemo/recipes/shaped.json" to """{"type":"minecraft:crafting_shaped","pattern":["#"],"key":{"#":{"item":"minecraft:oak_planks"}},"result":{"item":"minecraft:stick","count":4}}""",
                "data/synthdemo/recipes/smelt.json" to """{"type":"minecraft:smelting","ingredient":{"item":"minecraft:iron_ore"},"result":"minecraft:iron_ingot","experience":0.7,"cookingtime":200}""",
                "data/synthdemo/recipes/cut.json" to """{"type":"minecraft:stonecutting","ingredient":{"item":"minecraft:stone"},"result":"minecraft:stone_slab","count":2}""",
                "data/synthdemo/recipes/custom.json" to """{"type":"synthdemo:custom_mill","result":{"item":"minecraft:wheat"}}""",
                "data/synthdemo/tags/blocks/mineable.json" to """{"replace":false,"values":["minecraft:stone"]}""",
                "data/synthdemo/loot_tables/blocks/box.json" to """{"type":"minecraft:block"}""",
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected refusals: ${r.refusals}")

        val res = proj.resolve("resources")
        assertFalse(Files.exists(res.resolve("data/synthdemo/recipes")))
        assertFalse(Files.exists(res.resolve("data/synthdemo/tags/blocks")))
        assertFalse(Files.exists(res.resolve("data/synthdemo/loot_tables")))
        assertTrue(Files.isRegularFile(res.resolve("data/synthdemo/tags/block/mineable.json")))
        assertTrue(Files.isRegularFile(res.resolve("data/synthdemo/loot_table/blocks/box.json")))

        val shaped = res.resolve("data/synthdemo/recipe/shaped.json").readText()
        assertTrue(shaped.contains("\"id\": \"minecraft:stick\""), shaped)
        assertFalse(shaped.contains("\"item\": \"minecraft:stick\""), shaped)
        val smelt = res.resolve("data/synthdemo/recipe/smelt.json").readText()
        assertTrue(smelt.contains("\"id\": \"minecraft:iron_ingot\""), smelt)
        val cut = res.resolve("data/synthdemo/recipe/cut.json").readText()
        assertTrue(cut.contains("\"id\": \"minecraft:stone_slab\""), cut)
        assertTrue(cut.contains("\"count\": 2"), cut)
        val custom = res.resolve("data/synthdemo/recipe/custom.json").readText()
        assertTrue(custom.contains("\"item\":\"minecraft:wheat\""), "Custom recipe schema must be preserved verbatim: $custom")

        // Negative: collision between plural and singular + legacy result.nbt
        val badProj = tempDir.resolve("wave1-datapack-refusal")
        writeSyntheticProject(
            badProj,
            emptyMap(),
            extraResources = mapOf(
                "data/synthdemo/tags/items/a.json" to """{"values":["minecraft:apple"]}""",
                "data/synthdemo/tags/item/a.json" to """{"values":["minecraft:bread"]}""",
                "data/synthdemo/recipe/nbt_recipe.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[],"result":{"item":"minecraft:apple","nbt":"{Custom:1}"}}""",
            ),
        )
        val rBad = Fabric1201ResourceAndValidationPass(ctx).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.datapack-singular-dirs" }, "Expected dir collision refusal: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.recipe-json-schema" }, "Expected result.nbt refusal: ${rBad.refusals}")
    }

    @Test
    fun `migrates Wave 2 entity teleport, lootable container BE, block onUse, Session and LiteralTextContent, and jar-scoped sourceCompatibility`() {
        val proj = tempDir.resolve("wave2-core-rules")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/mixin/DemoLivingMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.entity.LivingEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(LivingEntity.class)
                    public abstract class DemoLivingMixin {
                        private void goUp(double y) {
                            Runnable r = () -> this.teleport(0.0, y, 0.0);
                            r.run();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedTeleport.java" to """
                    package com.synth.demo;
                    public class UnrelatedTeleport {
                        public void teleport(double x, double y, double z) {}
                        public void go() { this.teleport(1.0, 2.0, 3.0); }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoBarrelBe.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.entity.BarrelBlockEntity;
                    import net.minecraft.block.entity.ChestBlockEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.collection.DefaultedList;
                    public class DemoBarrelBe extends BarrelBlockEntity {
                        public void reset(DefaultedList<ItemStack> list, ChestBlockEntity other, PlayerEntity player) {
                            this.setInvStackList(list);
                            DefaultedList<ItemStack> cur = this.getInvStackList();
                            other.checkLootInteraction(player);
                        }
                        @Override
                        protected DefaultedList<ItemStack> getInvStackList() { return super.getInvStackList(); }
                        @Override
                        protected void setInvStackList(DefaultedList<ItemStack> list) { super.setInvStackList(list); }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedContainer.java" to """
                    package com.synth.demo;
                    public class UnrelatedContainer {
                        public void setInvStackList(Object o) {}
                        public void checkLootInteraction(Object p) {}
                        public void test() { this.setInvStackList(null); this.checkLootInteraction(null); }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoBarrelBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BarrelBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.ActionResult;
                    import net.minecraft.util.Hand;
                    import net.minecraft.util.hit.BlockHitResult;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public class DemoBarrelBlock extends BarrelBlock {
                        public DemoBarrelBlock(Settings s) { super(s); }
                        @Override
                        public ActionResult onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, Hand hand, BlockHitResult hit) {
                            if (world.isClient) return ActionResult.SUCCESS;
                            return super.onUse(state, world, pos, player, hand, hit);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/HandUsingBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BarrelBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.ActionResult;
                    import net.minecraft.util.Hand;
                    import net.minecraft.util.hit.BlockHitResult;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public class HandUsingBlock extends BarrelBlock {
                        public HandUsingBlock(Settings s) { super(s); }
                        @Override
                        public ActionResult onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, Hand hand, BlockHitResult hit) {
                            return hand == Hand.MAIN_HAND ? ActionResult.SUCCESS : ActionResult.PASS;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/TypesCheck.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.util.Session;
                    import net.minecraft.text.LiteralTextContent;
                    public class TypesCheck {
                        public Session s;
                        public LiteralTextContent lit = new LiteralTextContent("ok");
                    }
                """.trimIndent(),
            ),
            buildGradleExtra = """
                jar {
                    from("LICENSE")
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
            """.trimIndent(),
        )
        val ctx = Fabric1201SdkContext(null)
        val r1 = Fabric1201GradleBuildPass(ctx).apply(proj)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r1.errorCount, "Gradle errors: ${r1.refusals}")
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("project.java.sourceCompatibility = JavaVersion.VERSION_21"), build)
        assertTrue(build.contains("project.java.targetCompatibility = JavaVersion.VERSION_21"), build)

        val mixin = proj.resolve("java/com/synth/demo/mixin/DemoLivingMixin.java").readText()
        assertTrue(mixin.contains("this.requestTeleport(0.0, y, 0.0)"), mixin)
        val unrelatedTp = proj.resolve("java/com/synth/demo/UnrelatedTeleport.java").readText()
        assertTrue(unrelatedTp.contains("this.teleport(1.0, 2.0, 3.0)"), unrelatedTp)

        val be = proj.resolve("java/com/synth/demo/DemoBarrelBe.java").readText()
        assertTrue(be.contains("this.setHeldStacks(list)"), be)
        assertTrue(be.contains("this.getHeldStacks()"), be)
        assertTrue(be.contains("other.generateLoot(player)"), be)
        assertTrue(be.contains("protected DefaultedList<ItemStack> getHeldStacks()"), be)
        assertTrue(be.contains("protected void setHeldStacks(DefaultedList<ItemStack> list)"), be)
        val unrelatedBe = proj.resolve("java/com/synth/demo/UnrelatedContainer.java").readText()
        assertTrue(unrelatedBe.contains("this.setInvStackList(null)"), unrelatedBe)
        assertTrue(unrelatedBe.contains("this.checkLootInteraction(null)"), unrelatedBe)

        val barrel = proj.resolve("java/com/synth/demo/DemoBarrelBlock.java").readText()
        assertTrue(barrel.contains("onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, BlockHitResult hit)"), barrel)
        assertTrue(barrel.contains("super.onUse(state, world, pos, player, hit)"), barrel)
        val handBlock = proj.resolve("java/com/synth/demo/HandUsingBlock.java").readText()
        assertTrue(handBlock.contains("onUseWithItem("), "Hand-using onUse must migrate to onUseWithItem: $handBlock")
        assertTrue(handBlock.contains("Hand hand"), "Hand-using onUseWithItem must preserve Hand: $handBlock")
        assertTrue(handBlock.contains("ItemActionResult"), "Hand-using onUseWithItem must return ItemActionResult: $handBlock")

        val types = proj.resolve("java/com/synth/demo/TypesCheck.java").readText()
        assertTrue(types.contains("import net.minecraft.client.session.Session;"), types)
        assertTrue(types.contains("import net.minecraft.text.PlainTextContent.Literal;"), types)
        assertTrue(types.contains("public Literal lit = new Literal(\"ok\");"), types)
    }

    @Test
    fun `migrates multi-field S2C and C2S PacketByteBuf CustomPayload channels and refuses dynamic or ItemStack buf channels`() {
        val proj = tempDir.resolve("wave2-raw-payloads")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/net/DemoPackets.java" to """
                    package com.synth.demo.net;
                    import io.netty.buffer.Unpooled;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.Identifier;
                    public class DemoPackets {
                        public static final Identifier THIRST_SYNC = new Identifier("synthdemo", "thirst_sync");
                        public static final Identifier BREATH_C2S = new Identifier("synthdemo", "breath_c2s");
                        public static void sendS2C(ServerPlayerEntity player, int id, boolean flag) {
                            PacketByteBuf buf = new PacketByteBuf(Unpooled.buffer());
                            buf.writeInt(id);
                            buf.writeBoolean(flag);
                            player.networkHandler.sendPacket(new CustomPayloadS2CPacket(THIRST_SYNC, buf));
                        }
                        public static void initServer() {
                            ServerPlayNetworking.registerGlobalReceiver(BREATH_C2S, (server, player, handler, buf, sender) -> {
                                int power = buf.readInt();
                                server.execute(() -> player.setAir(power));
                            });
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/net/DemoClientPackets.java" to """
                    package com.synth.demo.net;
                    import io.netty.buffer.Unpooled;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.minecraft.network.PacketByteBuf;
                    public class DemoClientPackets {
                        public static void initClient() {
                            ClientPlayNetworking.registerGlobalReceiver(DemoPackets.THIRST_SYNC, (client, handler, buffer, sender) -> {
                                int id = buffer.readInt();
                                boolean flag = buffer.readBoolean();
                                client.execute(() -> { if (flag) System.out.println(id); });
                            });
                        }
                        public static void sendBreath(int power) {
                            PacketByteBuf b = new PacketByteBuf(Unpooled.buffer());
                            b.writeInt(power);
                            ClientPlayNetworking.send(DemoPackets.BREATH_C2S, b);
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "synthdemo",
              "version": "1.0.0",
              "entrypoints": { "main": ["com.synth.demo.DemoMain"] },
              "mixins": ["synthdemo.mixins.json"],
              "depends": { "fabricloader": ">=0.14.21", "fabric-api": "*" }
            }
            """.trimIndent() + "\n"
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val fmjText = proj.resolve("resources/fabric.mod.json").readText()
        assertTrue(fmjText.contains("ModPorterPayloadInit"), fmjText)
        assertTrue(
            fmjText.indexOf("ModPorterPayloadInit") < fmjText.indexOf("com.synth.demo.DemoMain"),
            "Generated ModPorterPayloadInit must be prepended before user main entrypoint so PayloadTypeRegistry runs before registerGlobalReceiver: $fmjText",
        )

        val srv = proj.resolve("java/com/synth/demo/net/DemoPackets.java").readText()
        assertTrue(srv.contains("import net.minecraft.network.packet.s2c.common.CustomPayloadS2CPacket;"), srv)
        assertTrue(srv.contains("ThirstSyncPayload.fromBuf(buf)"), srv)
        assertTrue(srv.contains("BreathC2sPayload.ID"), srv)
        assertTrue(srv.contains("modporterPayload.toBuf()"), srv)
        assertTrue(srv.contains("modporterContext.server()"), srv)
        assertTrue(srv.contains("modporterContext.player()"), srv)

        val cli = proj.resolve("java/com/synth/demo/net/DemoClientPackets.java").readText()
        assertTrue(cli.contains("ThirstSyncPayload.ID"), cli)
        assertTrue(cli.contains("ClientPlayNetworking.send(BreathC2sPayload.fromBuf(b))"), cli)

        val initFile = proj.resolve("java/com/synth/demo/net/modporter_compat/net/ModPorterPayloadInit.java").readText()
        assertTrue(initFile.contains("PayloadTypeRegistry.playS2C().register(ThirstSyncPayload.ID, ThirstSyncPayload.CODEC);"), initFile)
        assertTrue(initFile.contains("PayloadTypeRegistry.playC2S().register(BreathC2sPayload.ID, BreathC2sPayload.CODEC);"), initFile)

        // Negative: ItemStack read/write on raw PacketByteBuf must be explicitly refused
        val badItemPkt = tempDir.resolve("wave2-refuse-itemstack-pkt")
        writeSyntheticProject(
            badItemPkt,
            mapOf(
                "com/synth/demo/net/BadItemPkt.java" to """
                    package com.synth.demo.net;
                    import io.netty.buffer.Unpooled;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.Identifier;
                    public class BadItemPkt {
                        public static final Identifier ITEM_CH = new Identifier("synthdemo", "item_ch");
                        public static void send(ServerPlayerEntity p, ItemStack stack) {
                            PacketByteBuf b = new PacketByteBuf(Unpooled.buffer());
                            b.writeItemStack(stack);
                            p.networkHandler.sendPacket(new CustomPayloadS2CPacket(ITEM_CH, b));
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badItemPkt)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.custom-payload" }, "Expected refusal on writeItemStack: ${rBad.refusals}")
    }

    @Test
    fun `migrates @Shadow Entity teleport, Identifier factory helpers, method-reference PlayNetworking receivers, and BlockPointerImpl`() {
        val proj = tempDir.resolve("wave3a-rules")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPointerImpl;
                    public class DemoMod {
                        public static final String MOD_ID = "synthdemo";
                        public static Identifier id(String path) {
                            return new Identifier(MOD_ID, path);
                        }
                        public static Object wrap(BlockPointerImpl ptr) {
                            return ptr;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/net/MethodRefNet.java" to """
                    package com.synth.demo.net;
                    import com.synth.demo.DemoMod;
                    import io.netty.buffer.Unpooled;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.fabricmc.fabric.api.networking.v1.PacketSender;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.Identifier;
                    public class MethodRefNet {
                        public static final Identifier OPEN_BAG = DemoMod.id("open_bag");
                        public static void register() {
                            ServerPlayNetworking.registerGlobalReceiver(OPEN_BAG, MethodRefNet::onOpenBag);
                        }
                        private static void onOpenBag(MinecraftServer server, ServerPlayerEntity player, ServerPlayNetworkHandler handler, PacketByteBuf buf, PacketSender sender) {
                            int slot = buf.readInt();
                            server.execute(() -> player.setAir(slot));
                        }
                        public static void sendOpenBag(int slot) {
                            PacketByteBuf b = new PacketByteBuf(Unpooled.buffer());
                            b.writeInt(slot);
                            ClientPlayNetworking.send(OPEN_BAG, b);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoEntityShadowMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.entity.Entity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Entity.class)
                    public abstract class DemoEntityShadowMixin {
                        @Shadow
                        public abstract void teleport(double destX, double destY, double destZ);
                        private void hop(double y) {
                            this.teleport(0.0, y, 0.0);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val modSrc = proj.resolve("java/com/synth/demo/DemoMod.java").readText()
        assertTrue(modSrc.contains("import net.minecraft.util.math.BlockPointer;"), modSrc)
        assertTrue(modSrc.contains("wrap(BlockPointer ptr)"), modSrc)

        val netSrc = proj.resolve("java/com/synth/demo/net/MethodRefNet.java").readText()
        assertTrue(netSrc.contains("OpenBagPayload.ID"), netSrc)
        assertTrue(netSrc.contains("MethodRefNet.onOpenBag(modporterContext.server(), modporterContext.player(), modporterContext.player().networkHandler, modporterPayload.toBuf(), modporterContext.responseSender())"), netSrc)
        assertTrue(netSrc.contains("ClientPlayNetworking.send(OpenBagPayload.fromBuf(b))"), netSrc)

        val entMixin = proj.resolve("java/com/synth/demo/mixin/DemoEntityShadowMixin.java").readText()
        assertTrue(entMixin.contains("public abstract void requestTeleport(double destX, double destY, double destZ);"), entMixin)
        assertTrue(entMixin.contains("this.requestTeleport(0.0, y, 0.0);"), entMixin)

        // Negative: method-ref receiver reading removed readItemStack() must be refused
        val badRef = tempDir.resolve("wave3a-refuse-mref-itemstack")
        writeSyntheticProject(
            badRef,
            mapOf(
                "com/synth/demo/BadRefNet.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.networking.v1.PacketSender;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.Identifier;
                    public class BadRefNet {
                        public static final Identifier BAD_CH = new Identifier("synthdemo", "bad_ch");
                        public static void reg() {
                            ServerPlayNetworking.registerGlobalReceiver(BAD_CH, BadRefNet::handle);
                        }
                        private static void handle(MinecraftServer s, ServerPlayerEntity p, ServerPlayNetworkHandler h, PacketByteBuf b, PacketSender ps) {
                            b.readItemStack();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badRef)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.custom-payload" }, "Expected refusal on method-ref readItemStack: ${rBad.refusals}")
    }

    @Test
    fun `migrates Wave 3b FabricItemSettings, Block getCodec, BlockEntity WrapperLookup NBT, parenthesized PlayNetworking lambda, and UTF-8 BOM recipe JSON`() {
        val proj = tempDir.resolve("wave3b-rules")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoItems.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
                    import net.minecraft.item.Item;
                    public class DemoItems {
                        public static Item make() {
                            FabricItemSettings s = new FabricItemSettings().maxCount(16);
                            return new Item(s);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/GravityDemoBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.FallingBlock;
                    public class GravityDemoBlock extends FallingBlock {
                        public GravityDemoBlock(Settings settings) { super(settings); }
                    }
                """.trimIndent(),
                "com/synth/demo/CustomBe.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.entity.LootableContainerBlockEntity;
                    import net.minecraft.inventory.Inventories;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.util.collection.DefaultedList;
                    public abstract class CustomBe extends LootableContainerBlockEntity {
                        private DefaultedList<ItemStack> items;
                        @Override
                        public void readNbt(NbtCompound nbt) {
                            super.readNbt(nbt);
                            if (!this.deserializeLootTable(nbt)) {
                                Inventories.readNbt(nbt, this.items);
                            }
                        }
                        @Override
                        protected void writeNbt(NbtCompound nbt) {
                            super.writeNbt(nbt);
                            if (!this.serializeLootTable(nbt)) {
                                Inventories.writeNbt(nbt, this.items);
                            }
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ParenNet.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.util.Identifier;
                    public class ParenNet {
                        public static final Identifier SORT_CH = new Identifier("synthdemo", "sort_ch");
                        public static void reg() {
                            ServerPlayNetworking.registerGlobalReceiver(SORT_CH, ((server, player, handler, buf, sender) -> {
                                boolean b = buf.readBoolean();
                                server.execute(() -> player.setSilent(b));
                            }));
                        }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "data/synthdemo/recipes/bom_bag.json" to "\uFEFF{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"#\"],\"key\":{\"#\":{\"item\":\"minecraft:wheat\"}},\"result\":{\"item\":\"synthdemo:bag\",\"count\":1}}",
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val itemsSrc = proj.resolve("java/com/synth/demo/DemoItems.java").readText()
        assertFalse(itemsSrc.contains("FabricItemSettings"), itemsSrc)
        assertTrue(itemsSrc.contains("net.minecraft.item.Item.Settings"), itemsSrc)

        val gravSrc = proj.resolve("java/com/synth/demo/GravityDemoBlock.java").readText()
        assertTrue(gravSrc.contains("MODPORTER_CODEC = createCodec(GravityDemoBlock::new)"), gravSrc)
        assertTrue(gravSrc.contains("getCodec()"), gravSrc)

        val beSrc = proj.resolve("java/com/synth/demo/CustomBe.java").readText()
        assertTrue(beSrc.contains("readNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup registryLookup)"), beSrc)
        assertTrue(beSrc.contains("super.readNbt(nbt, registryLookup)"), beSrc)
        assertTrue(beSrc.contains("this.readLootTable(nbt)"), beSrc)
        assertTrue(beSrc.contains("Inventories.readNbt(nbt, this.items, registryLookup)"), beSrc)
        assertTrue(beSrc.contains("writeNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup registryLookup)"), beSrc)
        assertTrue(beSrc.contains("this.writeLootTable(nbt)"), beSrc)
        assertTrue(beSrc.contains("Inventories.writeNbt(nbt, this.items, registryLookup)"), beSrc)

        val netSrc = proj.resolve("java/com/synth/demo/ParenNet.java").readText()
        assertTrue(netSrc.contains("SortChPayload.ID"), netSrc)
        assertTrue(netSrc.contains("modporterPayload.toBuf()"), netSrc)

        val recipeText = proj.resolve("resources/data/synthdemo/recipe/bom_bag.json").readText()
        assertTrue(recipeText.contains("\"id\": \"synthdemo:bag\""), recipeText)
        assertFalse(recipeText.contains("\"item\": \"synthdemo:bag\""), recipeText)

        // Negative: FabricItemSettings.equipmentSlot(...) must be explicitly refused
        val badFis = tempDir.resolve("wave3b-refuse-fis-equip")
        writeSyntheticProject(
            badFis,
            mapOf(
                "com/synth/demo/BadFis.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
                    public class BadFis {
                        public Object make() {
                            return new FabricItemSettings().equipmentSlot(s -> null);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badFis)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.fabric-item-settings" }, "Expected refusal on equipmentSlot: ${rBad.refusals}")
    }

    @Test
    fun `migrates Wave 4 model render color, SheepEntity getRgbColor, BlockEntity toInitialChunkDataNbt, ItemStack components, Entity initDataTracker, tooltips, pickStack, EntityType create, and ItemStack NBT with explicit refusals`() {
        val proj = tempDir.resolve("wave4-rules")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoFeatureRenderer.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.model.Model;
                    import net.minecraft.client.render.VertexConsumer;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.entity.passive.SheepEntity;
                    public class DemoFeatureRenderer {
                        public void draw(Model m, MatrixStack ms, VertexConsumer vc, SheepEntity sheep) {
                            if (sheep.hasCustomName()) {
                                float[] rgb = SheepEntity.getRgbColor(sheep.getColor());
                                m.render(ms, vc, 15, 0, rgb[0], rgb[1], rgb[2], 1.0f);
                            }
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoDrawerBe.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.entity.LootableContainerBlockEntity;
                    import net.minecraft.inventory.Inventories;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.util.collection.DefaultedList;
                    public abstract class DemoDrawerBe extends LootableContainerBlockEntity {
                        private DefaultedList<ItemStack> items;
                        @Override
                        public NbtCompound toInitialChunkDataNbt() {
                            NbtCompound tag = new NbtCompound();
                            Inventories.writeNbt(tag, items, true);
                            return tag;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoDrawerBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.BlockView;
                    import net.minecraft.world.World;
                    public class DemoDrawerBlock extends Block {
                        public DemoDrawerBlock(Settings s) { super(s); }
                        public void onPlaced(World world, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
                            if (stack.hasCustomName() && world.getBlockEntity(pos) instanceof DemoDrawerBe be) {
                                be.setCustomName(stack.getName());
                            }
                        }
                        @Override
                        public ItemStack getPickStack(BlockView world, BlockPos pos, BlockState state) {
                            return ItemStack.canCombine(ItemStack.EMPTY, ItemStack.EMPTY) ? ItemStack.EMPTY : null;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoDisplayEntity.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    public abstract class DemoDisplayEntity extends LivingEntity {
                        private ItemStack held = ItemStack.EMPTY;
                        protected void onBreak(DamageSource src) {
                            drop(src);
                        }
                        @Override
                        protected void initDataTracker() {
                            super.initDataTracker();
                            dataTracker.startTracking(null, 0.0f);
                        }
                        @Override
                        public void writeCustomDataToNbt(NbtCompound nbt) {
                            NbtCompound out = new NbtCompound();
                            held.writeNbt(out);
                            nbt.put("Held", out);
                        }
                        @Override
                        public void readCustomDataFromNbt(NbtCompound nbt) {
                            held = ItemStack.fromNbt(nbt.getCompound("Held"));
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoLivingRenderer.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.entity.LivingEntityRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    public abstract class DemoLivingRenderer extends LivingEntityRenderer {
                        @Override
                        protected void setupTransforms(Object e, MatrixStack m, float a, float b, float c) {
                            super.setupTransforms(e, m, a, b, c);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoTooltipItem.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
                    import net.minecraft.client.item.TooltipContext;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public class DemoTooltipItem extends Item implements ItemTooltipCallback {
                        public DemoTooltipItem(Settings s) { super(s); }
                        @Override
                        public void appendTooltip(ItemStack stack, World world, List<Text> tooltip, TooltipContext context) {
                            super.appendTooltip(stack, world, tooltip, context);
                            tooltip.add(Text.literal("hi"));
                        }
                        @Override
                        public void getTooltip(ItemStack stack, TooltipContext ctx, List<Text> lines) {
                            lines.add(Text.literal("cb"));
                        }
                        public Object spawn(EntityType<?> et, ServerWorld sw, BlockPos pos) {
                            return et.create(sw, null, e -> {}, pos, null, true, false);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")

        val feat = ctx.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoFeatureRenderer.java"))
        assertTrue(feat.contains("sheep.hasCustomName()"), "Entity.hasCustomName must NOT be touched: $feat")
        assertTrue(feat.contains("ColorHelper.Argb.fromFloats(1.0f, rgb[0], rgb[1], rgb[2])"), feat)
        assertTrue(feat.contains("ColorHelper.Argb.getRed(modporterRgb)"), feat)

        val be = ctx.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoDrawerBe.java"))
        assertTrue(be.contains("toInitialChunkDataNbt(RegistryWrapper.WrapperLookup registryLookup)"), be)
        assertTrue(be.contains("Inventories.writeNbt(tag, items, true, registryLookup)"), be)

        val blk = ctx.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoDrawerBlock.java"))
        assertTrue(blk.contains("stack.contains(net.minecraft.component.DataComponentTypes.CUSTOM_NAME)"), blk)
        assertTrue(blk.contains("modporterBe.readComponents(modporterBe.createComponentMap()"), blk)
        assertTrue(blk.contains("ItemStack.areItemsAndComponentsEqual("), blk)
        assertTrue(blk.contains("getPickStack(WorldView world, BlockPos pos, BlockState state)"), blk)

        val ent = ctx.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoDisplayEntity.java"))
        assertTrue(ent.contains("initDataTracker(net.minecraft.entity.data.DataTracker.Builder builder)"), ent)
        assertTrue(ent.contains("super.initDataTracker(builder)"), ent)
        assertTrue(ent.contains("builder.add(null, 0.0f)"), ent)
        assertTrue(ent.contains("this.drop(modporterSw, src)"), ent)
        assertTrue(ent.contains("modporterStack.encode(this.getRegistryManager(), modporterOut)"), ent)
        assertTrue(ent.contains("ItemStack.fromNbtOrEmpty(this.getRegistryManager()"), ent)

        val ren = ctx.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoLivingRenderer.java"))
        assertTrue(ren.contains("setupTransforms(Object e, MatrixStack m, float a, float b, float c, float modporterScale)"), ren)
        assertTrue(ren.contains("super.setupTransforms(e, m, a, b, c, modporterScale)"), ren)

        val tip = ctx.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoTooltipItem.java"))
        assertTrue(tip.contains("appendTooltip(ItemStack stack, net.minecraft.item.Item.TooltipContext world, List<Text> tooltip, TooltipType context)"), tip)
        assertTrue(tip.contains("getTooltip(ItemStack stack, net.minecraft.item.Item.TooltipContext modporterTooltipContext, TooltipType ctx, List<Text> lines)"), tip)
        assertTrue(tip.contains("et.create(sw, e -> {") && !tip.contains("et.create(sw, null,"), tip)

        // Negative: appendTooltip accessing World and EntityType.create with non-null NBT must refuse explicitly;
        // commented-out Yarn line alongside officialMojangMappings must report OFFICIAL (not AMBIGUOUS).
        assertEquals(
            Fabric1201ProjectLayout.MappingMode.OFFICIAL,
            Fabric1201ProjectLayout.detectMappingMode("// mappings \"net.fabricmc:yarn:1.20.1+build.1:v2\"\nmappings loom.officialMojangMappings()\n"),
        )
        val badProj = tempDir.resolve("wave4-refusals")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadTooltipAndCreate.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.client.item.TooltipContext;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public class BadTooltipAndCreate extends Item {
                        public BadTooltipAndCreate(Settings s) { super(s); }
                        @Override
                        public void appendTooltip(ItemStack stack, World world, List<Text> tooltip, TooltipContext context) {
                            if (world != null) tooltip.add(Text.literal("" + world.getTime()));
                        }
                        public Object spawn(EntityType<?> et, ServerWorld sw, NbtCompound nbt, BlockPos pos) {
                            return et.create(sw, nbt, e -> {}, pos, null, true, false);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.item-tooltip" }, "Expected refusal when appendTooltip uses World: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.entity-type-create" }, "Expected refusal on non-null NbtCompound in EntityType.create: ${rBad.refusals}")
    }

    @Test
    fun `resolves cross-package wildcard-import inheritance and migrates MobEntity initialize Mixin hierarchies while refusing entityNbt reads`() {
        val proj = tempDir.resolve("wave4b-rules")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/base/WildcardParentEntity.java" to """
                    package com.synth.demo.base;
                    import net.minecraft.entity.*;
                    public abstract class WildcardParentEntity extends LivingEntity {
                        @Override
                        protected void initDataTracker() {
                            super.initDataTracker();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/sub/ChildDisplayEntity.java" to """
                    package com.synth.demo.sub;
                    import com.synth.demo.base.WildcardParentEntity;
                    public abstract class ChildDisplayEntity extends WildcardParentEntity {
                        @Override
                        protected void initDataTracker() {
                            super.initDataTracker();
                            dataTracker.startTracking(null, (byte) 0);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/base/WildcardParentBlock.java" to """
                    package com.synth.demo.base;
                    import net.minecraft.block.*;
                    public abstract class WildcardParentBlock extends HorizontalFacingBlock {
                        public WildcardParentBlock(Settings s) { super(s); }
                    }
                """.trimIndent(),
                "com/synth/demo/sub/ChildStackableBlock.java" to """
                    package com.synth.demo.sub;
                    import com.synth.demo.base.WildcardParentBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.ActionResult;
                    import net.minecraft.util.Hand;
                    import net.minecraft.util.hit.BlockHitResult;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public class ChildStackableBlock extends WildcardParentBlock {
                        public ChildStackableBlock(Settings s) { super(s); }
                        @Override
                        public ActionResult onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, Hand hand, BlockHitResult hit) {
                            if (hand == Hand.MAIN_HAND) return ActionResult.SUCCESS;
                            return super.onUse(state, world, pos, player, hand, hit);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/BaseMobInitMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.entity.EntityData;
                    import net.minecraft.entity.SpawnReason;
                    import net.minecraft.entity.mob.MobEntity;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.world.LocalDifficulty;
                    import net.minecraft.world.ServerWorldAccess;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(MobEntity.class)
                    public abstract class BaseMobInitMixin {
                        @Inject(method = "initialize(Lnet/minecraft/world/ServerWorldAccess;Lnet/minecraft/world/LocalDifficulty;Lnet/minecraft/entity/SpawnReason;Lnet/minecraft/entity/EntityData;Lnet/minecraft/nbt/NbtCompound;)Lnet/minecraft/entity/EntityData;", at = @At("RETURN"))
                        protected void onInitialize(ServerWorldAccess w, LocalDifficulty d, SpawnReason r, EntityData ed, NbtCompound entityNbt, CallbackInfoReturnable<EntityData> ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/SubMobInitMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.entity.EntityData;
                    import net.minecraft.entity.SpawnReason;
                    import net.minecraft.entity.passive.SheepEntity;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.world.LocalDifficulty;
                    import net.minecraft.world.ServerWorldAccess;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(SheepEntity.class)
                    public abstract class SubMobInitMixin extends BaseMobInitMixin {
                        @Override
                        protected void onInitialize(ServerWorldAccess w, LocalDifficulty d, SpawnReason r, EntityData ed, NbtCompound entityNbt, CallbackInfoReturnable<EntityData> ci) {
                            super.onInitialize(w, d, r, ed, entityNbt, ci);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(typedSdk).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")

        val childEnt = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/sub/ChildDisplayEntity.java"))
        assertTrue(childEnt.contains("initDataTracker(net.minecraft.entity.data.DataTracker.Builder builder)"), childEnt)
        assertTrue(childEnt.contains("super.initDataTracker(builder)"), childEnt)
        assertTrue(childEnt.contains("builder.add(null, (byte) 0)"), childEnt)

        val childBlk = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/sub/ChildStackableBlock.java"))
        assertTrue(childBlk.contains("onUseWithItem("), childBlk)
        assertTrue(childBlk.contains("super.onUseWithItem(modporterStack, state, world, pos, player, hand, hit)"), childBlk)

        val baseMix = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/mixin/BaseMobInitMixin.java"))
        assertFalse(baseMix.contains("Lnet/minecraft/nbt/NbtCompound;"), baseMix)
        assertFalse(baseMix.contains("NbtCompound entityNbt"), baseMix)
        val subMix = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/mixin/SubMobInitMixin.java"))
        assertFalse(subMix.contains("NbtCompound entityNbt"), subMix)
        assertTrue(subMix.contains("super.onInitialize(w, d, r, ed, ci)"), subMix)

        // Negative: subclass override reading entityNbt must refuse explicitly and leave hierarchy untouched
        val badMixProj = tempDir.resolve("wave4b-refuse-mobinit")
        writeSyntheticProject(
            badMixProj,
            mapOf(
                "com/synth/demo/mixin/BaseMobInitMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.entity.EntityData;
                    import net.minecraft.entity.SpawnReason;
                    import net.minecraft.entity.mob.MobEntity;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.world.LocalDifficulty;
                    import net.minecraft.world.ServerWorldAccess;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(MobEntity.class)
                    public abstract class BaseMobInitMixin {
                        @Inject(method = "initialize", at = @At("RETURN"))
                        protected void onInitialize(ServerWorldAccess w, LocalDifficulty d, SpawnReason r, EntityData ed, NbtCompound entityNbt, CallbackInfoReturnable<EntityData> ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/BadSubMobInitMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.entity.EntityData;
                    import net.minecraft.entity.SpawnReason;
                    import net.minecraft.entity.passive.SheepEntity;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.world.LocalDifficulty;
                    import net.minecraft.world.ServerWorldAccess;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(SheepEntity.class)
                    public abstract class BadSubMobInitMixin extends BaseMobInitMixin {
                        @Override
                        protected void onInitialize(ServerWorldAccess w, LocalDifficulty d, SpawnReason r, EntityData ed, NbtCompound entityNbt, CallbackInfoReturnable<EntityData> ci) {
                            if (entityNbt != null) System.out.println(entityNbt);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badMixProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.mob-initialize-mixin" }, "Expected refusal when override reads entityNbt: ${rBad.refusals}")
    }

    @Test
    fun `migrates Wave 6 PotionUtil, MapIcon constants, read-only custom ItemStack NBT, and ClickableWidget renderWidget with strict fail-closed refusals`() {
        val proj = tempDir.resolve("wave6-rules")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoPotionsAndMap.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.entity.effect.StatusEffectInstance;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.Items;
                    import net.minecraft.item.map.MapIcon;
                    import net.minecraft.item.map.MapState;
                    import net.minecraft.potion.Potion;
                    import net.minecraft.potion.PotionUtil;
                    import net.minecraft.potion.Potions;
                    import net.minecraft.util.math.BlockPos;
                    public class DemoPotionsAndMap {
                        public ItemStack makeWater(Potion custom) {
                            ItemStack s1 = PotionUtil.setPotion(new ItemStack(Items.POTION), Potions.WATER);
                            ItemStack s2 = PotionUtil.setPotion(new ItemStack(Items.POTION), custom);
                            if (PotionUtil.getPotion(s1) == Potions.WATER) {
                                int col = PotionUtil.getColor(s1);
                                List<StatusEffectInstance> effs = PotionUtil.getPotionEffects(s2);
                                MapState.addDecorationsNbt(s1, BlockPos.ORIGIN, "+", MapIcon.Type.RED_X);
                                if (col >= 0 && effs != null) return s1;
                            }
                            return s2;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoCustomDataAndWidget.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.client.gui.widget.ButtonWidget;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    public abstract class DemoCustomDataAndWidget extends ButtonWidget {
                        public String readModTag(ItemStack stack) {
                            if (!stack.hasNbt()) return "";
                            NbtCompound tag = stack.getNbt();
                            if (tag != null && tag.contains("synth_owner")) {
                                return tag.getString("synth_owner");
                            }
                            return "";
                        }
                        public void writeModTag(ItemStack stack, NbtCompound custom) {
                            stack.setNbt(custom);
                        }
                        @Override
                        public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
                            super.render(ctx, mouseX, mouseY, delta);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val potSrc = proj.resolve("java/com/synth/demo/DemoPotionsAndMap.java").readText()
        assertFalse(potSrc.contains("PotionUtil"), potSrc)
        assertFalse(potSrc.contains("MapIcon"), potSrc)
        assertTrue(potSrc.contains("PotionContentsComponent"), potSrc)
        assertTrue(potSrc.contains("Registries.POTION.getEntry(modporterPotion)"), potSrc)
        assertTrue(potSrc.contains(".matches(Potions.WATER)"), potSrc)
        assertTrue(potSrc.contains(".getColor()"), potSrc)
        assertTrue(potSrc.contains(".getEffects()"), potSrc)
        assertTrue(potSrc.contains("net.minecraft.item.map.MapDecorationTypes.RED_X"), potSrc)

        val wSrc = proj.resolve("java/com/synth/demo/DemoCustomDataAndWidget.java").readText()
        assertTrue(wSrc.contains("stack.contains(net.minecraft.component.DataComponentTypes.CUSTOM_DATA)"), wSrc)
        assertTrue(wSrc.contains("modporterNbt.copyNbt()"), wSrc)
        assertTrue(wSrc.contains("NbtComponent.set(net.minecraft.component.DataComponentTypes.CUSTOM_DATA"), wSrc)
        assertTrue(wSrc.contains("public void renderWidget(DrawContext ctx, int mouseX, int mouseY, float delta)"), wSrc)
        assertTrue(wSrc.contains("super.renderWidget(ctx, mouseX, mouseY, delta)"), wSrc)

        // Negative: @Mixin(PotionUtil.class), reserved vanilla NBT key ("Enchantments"), mutating getNbt(), and UV TexturedButtonWidget must all refuse explicitly
        val badProj = tempDir.resolve("wave6-refusals")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadPotionMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.potion.PotionUtil;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(PotionUtil.class)
                    public class BadPotionMixin {}
                """.trimIndent(),
                "com/synth/demo/BadNbtAndButton.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.widget.TexturedButtonWidget;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.util.Identifier;
                    public class BadNbtAndButton extends TexturedButtonWidget {
                        public BadNbtAndButton(Identifier tex) {
                            super(0, 0, 10, 10, 0, 0, 10, tex, 16, 16, null);
                        }
                        public void mutateNbt(ItemStack stack) {
                            NbtCompound tag = stack.getNbt();
                            tag.putInt("x", 1);
                        }
                        public boolean hasVanillaEnch(ItemStack stack) {
                            return stack.hasNbt() && stack.getNbt().contains("Enchantments");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.potion-contents" }, "Expected refusal on @Mixin(PotionUtil.class): ${rBad.refusals}")
        assertTrue(rBad.refusals.count { it.ruleId == "fabric.h1.item-stack-custom-data" } >= 2, "Expected refusals on mutating/vanilla NBT: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.clickable-widget-render" }, "Expected refusal on legacy UV TexturedButtonWidget: ${rBad.refusals}")
    }

    @Test
    fun `migrates static LootableContainerBlockEntity setLootTable, registerReceiver, and inline constant payload channels with fail-closed refusals`() {
        val proj = tempDir.resolve("wave7-loot-net")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoLootAndNet.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.block.entity.LootableContainerBlockEntity;
                    import net.minecraft.loot.LootTables;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.random.Random;
                    import net.minecraft.world.ServerWorldAccess;
                    public interface DemoLootAndNet {
                        Identifier MILK_SYNC = new Identifier("synthdemo", "milk_sync");
                        static void fillChest(ServerWorldAccess world, Random random, BlockPos pos, Identifier customId) {
                            LootableContainerBlockEntity.setLootTable(world, random, pos, LootTables.END_CITY_TREASURE_CHEST);
                            LootableContainerBlockEntity.setLootTable(world, random, pos, customId);
                        }
                        static void setupNet(ServerPlayNetworkHandler netHandler, ServerPlayerEntity player) {
                            ClientPlayNetworking.registerReceiver(MILK_SYNC, (client, handler, buf, sender) -> {
                                int v = buf.readInt();
                            });
                            ServerPlayNetworking.send(player, MILK_SYNC, PacketByteBufs.create());
                            ServerPlayNetworking.registerReceiver(netHandler, new Identifier("synthdemo", "lock_mode"), (server, p, h, buf, sender) -> {
                                boolean b = buf.readBoolean();
                            });
                            ClientPlayNetworking.send(new Identifier("synthdemo", "lock_mode"), PacketByteBufs.create());
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val src = proj.resolve("java/com/synth/demo/DemoLootAndNet.java").readText()
        assertTrue(src.contains("LootableInventory.setLootTable(world, random, pos, LootTables.END_CITY_TREASURE_CHEST)"), src)
        assertTrue(src.contains("LootableInventory.setLootTable(world, random, pos, net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.LOOT_TABLE, customId))"), src)
        assertTrue(src.contains("ClientPlayNetworking.registerReceiver(MilkSyncPayload.ID"), src)
        assertTrue(src.contains("ServerPlayNetworking.send(player, MilkSyncPayload.fromBuf("), src)
        assertTrue(src.contains("ServerPlayNetworking.registerReceiver(netHandler, LockModePayload.ID"), src)
        assertTrue(src.contains("ClientPlayNetworking.send(LockModePayload.fromBuf("), src)
        assertTrue(proj.resolve("java/com/synth/demo/modporter_compat/net/MilkSyncPayload.java").isRegularFile())
        assertTrue(proj.resolve("java/com/synth/demo/modporter_compat/net/LockModePayload.java").isRegularFile())

        // Negative: unprovable 4th arg to setLootTable and non-constant inline channel must refuse
        val badProj = tempDir.resolve("wave7-loot-net-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadLootAndNet.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.minecraft.block.entity.LootableContainerBlockEntity;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.random.Random;
                    import net.minecraft.world.ServerWorldAccess;
                    public class BadLootAndNet {
                        public void bad(ServerWorldAccess w, Random r, BlockPos p, Object unknownLoot, String dynPath, PacketByteBuf buf) {
                            LootableContainerBlockEntity.setLootTable(w, r, p, unknownLoot);
                            ClientPlayNetworking.send(new Identifier("synthdemo", dynPath), buf);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.lootable-container-be" }, "Expected refusal on unprovable lootTable arg: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.custom-payload" }, "Expected refusal on non-constant inline channel: ${rBad.refusals}")
    }

    @Test
    fun `migrates full ItemStack NBT copy and CauldronBehavior ActionResult lambdas with lambda parameter inference and refusal`() {
        val proj = tempDir.resolve("wave7-cauldron")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoCauldron.java" to """
                    package com.synth.demo;
                    import java.util.Map;
                    import net.minecraft.block.Blocks;
                    import net.minecraft.block.cauldron.CauldronBehavior;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.ActionResult;
                    public class DemoCauldron {
                        private static final CauldronBehavior WASH = (state, world, pos, player, hand, stack) -> {
                            ItemStack clean = new ItemStack(Blocks.SHULKER_BOX);
                            if (stack.hasNbt()) {
                                clean.setNbt(stack.getNbt().copy());
                            }
                            if (world.isClient) {
                                return ActionResult.PASS;
                            }
                            return ActionResult.success(world.isClient);
                        };
                        public static void register(Item item) {
                            CauldronBehavior.WATER_CAULDRON_BEHAVIOR.put(item, WASH);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val src = proj.resolve("java/com/synth/demo/DemoCauldron.java").readText()
        assertTrue(src.contains("clean.applyChanges(stack.getComponentChanges())"), src)
        assertFalse(src.contains("setNbt"), src)
        assertTrue(src.contains("ItemActionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION"), src)
        assertTrue(src.contains("ItemActionResult.success(world.isClient)"), src)
        assertTrue(src.contains("CauldronBehavior.WATER_CAULDRON_BEHAVIOR.map().put(item, WASH)"), src)

        // Negative: CauldronBehavior lambda returning unprovable expression must refuse
        val badProj = tempDir.resolve("wave7-cauldron-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadCauldron.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.cauldron.CauldronBehavior;
                    public class BadCauldron {
                        private static final CauldronBehavior BAD = (state, world, pos, player, hand, stack) -> {
                            return unknownHelper();
                        };
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.cauldron-behavior" }, "Expected refusal on unprovable CauldronBehavior return: ${rBad.refusals}")
    }

    @Test
    fun `migrates code-registered PaintingVariant to data-driven painting_variant JSON and refuses external refs or non-16px dims`() {
        val proj = tempDir.resolve("wave7-paintings")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    public class DemoMod {
                        public static final String MODID = "synthpaint";
                    }
                """.trimIndent(),
                "com/synth/demo/DemoPaintings.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.decoration.painting.PaintingVariant;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.registry.Registry;
                    import net.minecraft.util.Identifier;
                    public class DemoPaintings {
                        public static final PaintingVariant SUNSET = registerPainting("sunset_art", new PaintingVariant(32, 16));
                        public static final PaintingVariant SUNRISE = registerPainting("sunrise_art", new PaintingVariant(32, 16));
                        public static final PaintingVariant TOWER = registerPainting("tall_tower", new PaintingVariant(16, 48));
                        private static PaintingVariant registerPainting(String name, PaintingVariant pv) {
                            return Registry.register(Registries.PAINTING_VARIANT, new Identifier(DemoMod.MODID, name), pv);
                        }
                        public static void registerPaintings() {
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val pSrc = proj.resolve("java/com/synth/demo/DemoPaintings.java").readText()
        assertFalse(pSrc.contains("PAINTING_VARIANT"), pSrc)
        assertFalse(pSrc.contains("new PaintingVariant"), pSrc)
        assertTrue(pSrc.contains("public static void registerPaintings()"), pSrc)

        val sunsetJson = proj.resolve("resources/data/synthpaint/painting_variant/sunset_art.json")
        val sunriseJson = proj.resolve("resources/data/synthpaint/painting_variant/sunrise_art.json")
        val towerJson = proj.resolve("resources/data/synthpaint/painting_variant/tall_tower.json")
        assertTrue(sunsetJson.isRegularFile(), "Expected generated sunset_art.json")
        assertTrue(sunriseJson.isRegularFile(), "Expected generated sunrise_art.json (same dims as sunset_art)")
        assertTrue(towerJson.isRegularFile(), "Expected generated tall_tower.json")
        assertTrue(sunsetJson.readText().contains("\"asset_id\": \"synthpaint:sunset_art\""), sunsetJson.readText())
        assertTrue(sunsetJson.readText().contains("\"width\": 2"), sunsetJson.readText())
        assertTrue(sunsetJson.readText().contains("\"height\": 1"), sunsetJson.readText())
        assertTrue(towerJson.readText().contains("\"width\": 1") && towerJson.readText().contains("\"height\": 3"), towerJson.readText())

        // Negative: external reference to PaintingVariant field or non-16px width must refuse cleanly without emitting JSON
        val badProj = tempDir.resolve("wave7-paintings-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadPaintings.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.decoration.painting.PaintingVariant;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.registry.Registry;
                    import net.minecraft.util.Identifier;
                    public class BadPaintings {
                        public static final PaintingVariant ODD = Registry.register(Registries.PAINTING_VARIANT, new Identifier("synthpaint", "odd"), new PaintingVariant(20, 16));
                        public static final PaintingVariant USED = Registry.register(Registries.PAINTING_VARIANT, new Identifier("synthpaint", "used"), new PaintingVariant(16, 16));
                        public static PaintingVariant expose() { return USED; }
                    }
                """.trimIndent(),
            ),
        )
        val badCtx = Fabric1201SdkContext(null)
        val rBad = Fabric1201TypedApiPass(badCtx).apply(badProj)
        assertTrue(rBad.refusals.count { it.ruleId == "fabric.h1.painting-variant-datapack" } >= 2, "Expected refusals on non-16px and referenced PaintingVariant: ${rBad.refusals}")
        assertTrue(badCtx.generatedResources(badProj).isEmpty(), "Refused painting migration must not emit partial resources")
    }

    @Test
    fun `migrates FabricLanguageProvider, FabricRecipeProvider, FoodComponent Builder nutrition, and 4-arg ToolItem constructors with fail-closed refusals`() {
        val proj = tempDir.resolve("wave7-datagen-tools")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoDataGenAndTools.java" to """
                    package com.synth.demo;
                    import java.util.function.Consumer;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataOutput;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricLanguageProvider;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricRecipeProvider;
                    import net.minecraft.data.server.recipe.RecipeJsonProvider;
                    import net.minecraft.item.FoodComponent;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.PickaxeItem;
                    import net.minecraft.item.SwordItem;
                    import net.minecraft.item.ToolMaterial;
                    public class DemoDataGenAndTools {
                        public static final FoodComponent SNACK = new FoodComponent.Builder().hunger(5).saturationModifier(0.4f).build();
                        public static Item makeSword(ToolMaterial mat) {
                            return new SwordItem(mat, 7, -2.2f, new Item.Settings());
                        }
                        public static Item makePick(ToolMaterial mat) {
                            return new PickaxeItem(mat, 4, -2.8f, new Item.Settings());
                        }
                        public static class LangGen extends FabricLanguageProvider {
                            protected LangGen(FabricDataOutput output) { super(output); }
                            @Override
                            public void generateTranslations(TranslationBuilder builder) {
                                builder.add("item.synth.snack", "Snack");
                            }
                        }
                        public static class RecipeGen extends FabricRecipeProvider {
                            public RecipeGen(FabricDataOutput output) { super(output); }
                            @Override
                            public void generate(Consumer<RecipeJsonProvider> exporter) {
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val src = proj.resolve("java/com/synth/demo/DemoDataGenAndTools.java").readText()
        assertTrue(src.contains(".nutrition(5)"), src)
        assertFalse(src.contains(".hunger(5)"), src)
        assertTrue(src.contains("SwordItem.createAttributeModifiers(mat, 7, -2.2f)"), src)
        assertTrue(src.contains("MiningToolItem.createAttributeModifiers(mat, 4, -2.8f)"), src)
        assertTrue(src.contains("CompletableFuture<net.minecraft.registry.RegistryWrapper.WrapperLookup> registryLookup"), src)
        assertTrue(src.contains("super(output, registryLookup)"), src)
        assertTrue(src.contains("generateTranslations(net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup, TranslationBuilder builder)"), src)
        assertTrue(src.contains("generate(RecipeExporter exporter)"), src)
        assertFalse(src.contains("RecipeJsonProvider"), src)

        // Negative: FoodComponent.Builder.meat(), side-effecting ToolMaterial call, and Consumer.andThen on RecipeJsonProvider must refuse
        val badProj = tempDir.resolve("wave7-datagen-tools-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadDataGenAndTools.java" to """
                    package com.synth.demo;
                    import java.util.function.Consumer;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataOutput;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricRecipeProvider;
                    import net.minecraft.data.server.recipe.RecipeJsonProvider;
                    import net.minecraft.item.FoodComponent;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.SwordItem;
                    import net.minecraft.item.ToolMaterial;
                    public class BadDataGenAndTools {
                        public static final FoodComponent STEAK = new FoodComponent.Builder().hunger(6).meat().build();
                        public static Item makeBadSword() {
                            return new SwordItem(nextMaterial(), 7, -2.2f, new Item.Settings());
                        }
                        private static ToolMaterial nextMaterial() { return null; }
                        public static class BadRecipes extends FabricRecipeProvider {
                            public BadRecipes(FabricDataOutput output) { super(output); }
                            @Override
                            public void generate(Consumer<RecipeJsonProvider> exporter) {
                                exporter.andThen(p -> {});
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.food-component" }, "Expected refusal on FoodComponent.Builder.meat(): ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.tool-item-ctor" }, "Expected refusal on side-effecting ToolMaterial expr: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.fabric-datagen" }, "Expected refusal on Consumer.andThen in FabricRecipeProvider: ${rBad.refusals}")
    }

    @Test
    fun `migrates SpecialCraftingRecipe, zero-field ShapedRecipe plus RecipeSerializer MapCodec PacketCodec, and CraftingRecipe Mixin with fail-closed refusals`() {
        val proj = tempDir.resolve("wave8-recipes")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoColorRecipe.java" to """
                    package com.synth.demo;
                    import net.minecraft.inventory.RecipeInputInventory;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.recipe.SpecialCraftingRecipe;
                    import net.minecraft.recipe.book.CraftingRecipeCategory;
                    import net.minecraft.registry.DynamicRegistryManager;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.world.World;
                    public class DemoColorRecipe extends SpecialCraftingRecipe {
                        public DemoColorRecipe(Identifier id, CraftingRecipeCategory category) {
                            super(id, category);
                        }
                        @Override
                        public boolean matches(RecipeInputInventory inv, World world) {
                            for (int i = 0; i < inv.size(); i++) {
                                if (!inv.getStack(i).isEmpty()) return true;
                            }
                            return false;
                        }
                        @Override
                        public ItemStack craft(RecipeInputInventory inv, DynamicRegistryManager reg) {
                            return inv.getStack(0).copy();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoShapedRecipe.java" to """
                    package com.synth.demo;
                    import com.google.gson.JsonObject;
                    import java.util.Map;
                    import net.minecraft.inventory.RecipeInputInventory;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.recipe.Ingredient;
                    import net.minecraft.recipe.RecipeSerializer;
                    import net.minecraft.recipe.ShapedRecipe;
                    import net.minecraft.recipe.book.CraftingRecipeCategory;
                    import net.minecraft.registry.DynamicRegistryManager;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.JsonHelper;
                    import net.minecraft.util.collection.DefaultedList;
                    public class DemoShapedRecipe extends ShapedRecipe {
                        public DemoShapedRecipe(Identifier id, String group, CraftingRecipeCategory cat, int w, int h, DefaultedList<Ingredient> in, ItemStack out, boolean notif) {
                            super(id, group, cat, w, h, in, out, notif);
                        }
                        public DemoShapedRecipe(Identifier id, String group, CraftingRecipeCategory cat, int w, int h, DefaultedList<Ingredient> in, ItemStack out) {
                            this(id, group, cat, w, h, in, out, true);
                        }
                        @Override
                        public ItemStack craft(RecipeInputInventory inv, DynamicRegistryManager reg) {
                            ItemStack out = this.getOutput(reg).copy();
                            NbtCompound nbt = inv.getStack(4).getNbt();
                            if (nbt != null) {
                                out.setNbt(nbt.copy());
                            }
                            return out;
                        }
                        static Map<String, Ingredient> readSymbols(JsonObject json) {
                            Ingredient.fromJson(json);
                            return Map.of();
                        }
                        public static class Serializer implements RecipeSerializer<DemoShapedRecipe> {
                            @Override
                            public DemoShapedRecipe read(Identifier id, JsonObject json) {
                                String g = JsonHelper.getString(json, "group", "");
                                readSymbols(JsonHelper.getObject(json, "key"));
                                return new DemoShapedRecipe(id, g, CraftingRecipeCategory.MISC, 1, 1, DefaultedList.of(), ItemStack.EMPTY, true);
                            }
                            @Override
                            public DemoShapedRecipe read(Identifier id, PacketByteBuf buf) {
                                return new DemoShapedRecipe(id, "", CraftingRecipeCategory.MISC, 1, 1, DefaultedList.of(), buf.readItemStack(), true);
                            }
                            @Override
                            public void write(PacketByteBuf buf, DemoShapedRecipe recipe) {
                                buf.writeItemStack(recipe.getOutput(null));
                            }
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoColorMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.inventory.RecipeInputInventory;
                    import net.minecraft.recipe.ShulkerBoxColoringRecipe;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(ShulkerBoxColoringRecipe.class)
                    public class DemoColorMixin {
                        @Inject(method = "matches", at = @At("HEAD"), cancellable = true)
                        public void matches(RecipeInputInventory inv, World world, CallbackInfoReturnable<Boolean> cir) {
                            if (inv.size() > 0 && inv.getStack(0).isEmpty()) cir.setReturnValue(false);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val colorSrc = proj.resolve("java/com/synth/demo/DemoColorRecipe.java").readText()
        assertTrue(colorSrc.contains("public DemoColorRecipe(CraftingRecipeCategory category)"), colorSrc)
        assertTrue(colorSrc.contains("super(category);"), colorSrc)
        assertTrue(colorSrc.contains("matches(CraftingRecipeInput inv, World world)"), colorSrc)
        assertTrue(colorSrc.contains("inv.getSize()") && colorSrc.contains("inv.getStackInSlot("), colorSrc)
        assertTrue(colorSrc.contains("craft(CraftingRecipeInput inv, net.minecraft.registry.RegistryWrapper.WrapperLookup reg)"), colorSrc)

        val shapedSrc = proj.resolve("java/com/synth/demo/DemoShapedRecipe.java").readText()
        assertTrue(shapedSrc.contains("RawShapedRecipe modporterRaw"), shapedSrc)
        assertTrue(shapedSrc.contains("this.getResult(reg).copy()"), shapedSrc)
        assertTrue(shapedSrc.contains("out.applyChanges(inv.getStackInSlot(4).getComponentChanges())"), shapedSrc)
        assertTrue(shapedSrc.contains("ShapedRecipe.Serializer.CODEC.xmap"), shapedSrc)
        assertTrue(shapedSrc.contains("ShapedRecipe.Serializer.PACKET_CODEC.xmap"), shapedSrc)
        assertTrue(shapedSrc.contains("packetCodec()"), shapedSrc)
        assertFalse(shapedSrc.contains("Ingredient.fromJson"), shapedSrc)

        val mixinSrc = proj.resolve("java/com/synth/demo/DemoColorMixin.java").readText()
        assertTrue(mixinSrc.contains("matches(CraftingRecipeInput inv, World world"), mixinSrc)
        assertTrue(mixinSrc.contains("inv.getSize()") && mixinSrc.contains("inv.getStackInSlot(0)"), mixinSrc)

        // Negative: stateful ShapedRecipe with instance field + custom JSON key + mutating inv.setStack must refuse
        val badProj = tempDir.resolve("wave8-recipes-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadStatefulRecipe.java" to """
                    package com.synth.demo;
                    import com.google.gson.JsonObject;
                    import net.minecraft.inventory.RecipeInputInventory;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.recipe.Ingredient;
                    import net.minecraft.recipe.RecipeSerializer;
                    import net.minecraft.recipe.ShapedRecipe;
                    import net.minecraft.recipe.book.CraftingRecipeCategory;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.JsonHelper;
                    import net.minecraft.util.collection.DefaultedList;
                    import net.minecraft.world.World;
                    public class BadStatefulRecipe extends ShapedRecipe {
                        private final int bonus;
                        public BadStatefulRecipe(Identifier id, String g, CraftingRecipeCategory c, int w, int h, DefaultedList<Ingredient> in, ItemStack out, boolean n) {
                            super(id, g, c, w, h, in, out, n);
                            this.bonus = 5;
                        }
                        @Override
                        public boolean matches(RecipeInputInventory inv, World world) {
                            inv.setStack(0, ItemStack.EMPTY);
                            return false;
                        }
                        public static class Serializer implements RecipeSerializer<BadStatefulRecipe> {
                            @Override
                            public BadStatefulRecipe read(Identifier id, JsonObject json) {
                                JsonHelper.getInt(json, "custom_bonus", 1);
                                return null;
                            }
                            @Override
                            public BadStatefulRecipe read(Identifier id, PacketByteBuf buf) { return null; }
                            @Override
                            public void write(PacketByteBuf buf, BadStatefulRecipe recipe) {}
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.count { it.ruleId == "fabric.h1.recipe-codec-api" } >= 2, "Expected refusals on stateful serializer and inv.setStack: ${rBad.refusals}")
    }

    @Test
    fun `migrates BlockWithEntity validateTicker, ShulkerEntity calculateBoundingBox, static-imported CauldronBehavior map, and AbstractCauldronBlockMixin`() {
        val proj = tempDir.resolve("wave8-blocks-cauldron")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoShulkerBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.ShulkerBoxBlock;
                    import net.minecraft.block.entity.BlockEntity;
                    import net.minecraft.block.entity.BlockEntityTicker;
                    import net.minecraft.block.entity.BlockEntityType;
                    import net.minecraft.entity.mob.ShulkerEntity;
                    import net.minecraft.util.DyeColor;
                    import net.minecraft.util.math.Box;
                    import net.minecraft.util.math.Direction;
                    import net.minecraft.world.World;
                    public class DemoShulkerBlock extends ShulkerBoxBlock {
                        public DemoShulkerBlock(DyeColor color, Settings settings) { super(color, settings); }
                        @Override
                        public <T extends BlockEntity> BlockEntityTicker<T> getTicker(World world, BlockState state, BlockEntityType<T> type) {
                            return checkType(type, BlockEntityType.SHULKER_BOX, null);
                        }
                        public Box openBox(Direction facing) {
                            return ShulkerEntity.calculateBoundingBox(facing, 0.0F, 0.5F);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoStaticCauldron.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.cauldron.CauldronBehavior;
                    import net.minecraft.item.Item;
                    import net.minecraft.util.ActionResult;
                    import static net.minecraft.block.cauldron.CauldronBehavior.WATER_CAULDRON_BEHAVIOR;
                    public class DemoStaticCauldron {
                        public static final CauldronBehavior ACT = (s, w, p, pl, h, st) -> ActionResult.success(w.isClient);
                        public static void init(Item item) { WATER_CAULDRON_BEHAVIOR.put(item, ACT); }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoCauldronMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.AbstractCauldronBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.ActionResult;
                    import net.minecraft.util.Hand;
                    import net.minecraft.util.hit.BlockHitResult;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(AbstractCauldronBlock.class)
                    public class DemoCauldronMixin {
                        @Inject(method = "onUse", at = @At("HEAD"), cancellable = true)
                        public void onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, Hand hand, BlockHitResult hit, CallbackInfoReturnable<ActionResult> cir) {
                            cir.setReturnValue(ActionResult.PASS);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val blkSrc = proj.resolve("java/com/synth/demo/DemoShulkerBlock.java").readText()
        assertTrue(blkSrc.contains("validateTicker(type, BlockEntityType.SHULKER_BOX, null)"), blkSrc)
        assertTrue(blkSrc.contains("ShulkerEntity.calculateBoundingBox(1.0F, facing, 0.0F, 0.5F)"), blkSrc)

        val scSrc = proj.resolve("java/com/synth/demo/DemoStaticCauldron.java").readText()
        assertTrue(scSrc.contains("WATER_CAULDRON_BEHAVIOR.map().put(item, ACT)"), scSrc)
        assertTrue(scSrc.contains("ItemActionResult.success(w.isClient)"), scSrc)

        val cmSrc = proj.resolve("java/com/synth/demo/DemoCauldronMixin.java").readText()
        assertTrue(cmSrc.contains("\"onUseWithItem\""), cmSrc)
        assertTrue(cmSrc.contains("net.minecraft.item.ItemStack modporterStack"), cmSrc)
        assertTrue(cmSrc.contains("CallbackInfoReturnable<net.minecraft.util.ItemActionResult>"), cmSrc)
        assertTrue(cmSrc.contains("ItemActionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION"), cmSrc)
    }

    @Test
    fun `migrates ItemStack damage break callback, FlowableFluid getMaxFlowDistance, and Snowman Spawner renames with fail-closed refusal`() {
        val proj = tempDir.resolve("wave8-damage-fluid")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoDamageFluid.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.entity.feature.SnowmanPumpkinFeatureRenderer;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.fluid.FlowableFluid;
                    import net.minecraft.item.ItemUsageContext;
                    import net.minecraft.world.WorldView;
                    import net.minecraft.world.spawner.Spawner;
                    public abstract class DemoDamageFluid extends FlowableFluid {
                        public void useShovel(ItemUsageContext context, PlayerEntity player) {
                            context.getStack().damage(1, player, p -> p.sendToolBreakStatus(context.getHand()));
                        }
                        @Override
                        protected int getFlowSpeed(WorldView world) {
                            return 4;
                        }
                        public Spawner spawnerRef;
                        public Class<?> rendererRef() { return SnowmanPumpkinFeatureRenderer.class; }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val src = proj.resolve("java/com/synth/demo/DemoDamageFluid.java").readText()
        assertTrue(src.contains("context.getStack().damage(1, player, net.minecraft.entity.LivingEntity.getSlotForHand(context.getHand()))"), src)
        assertTrue(src.contains("protected int getMaxFlowDistance(WorldView world)"), src)
        assertTrue(src.contains("SpecialSpawner"), src)
        assertTrue(src.contains("SnowGolemPumpkinFeatureRenderer"), src)

        // Negative: custom side-effect callback in ItemStack.damage must refuse
        val badProj = tempDir.resolve("wave8-damage-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadDamage.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.item.ItemStack;
                    public class BadDamage {
                        public void hit(ItemStack stack, LivingEntity e) {
                            stack.damage(1, e, p -> p.kill());
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.item-stack-damage" }, "Expected refusal on custom ItemStack.damage callback: ${rBad.refusals}")
    }

    @Test
    fun `migrates Wave 8b cauldron interact mixin, initDataTracker mixin, block loot datagen, HudRenderCallback, and ConcretePowderBlock shadow with strict refusals`() {
        val proj = tempDir.resolve("wave8b-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/CauldronInteractMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.AbstractCauldronBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.cauldron.CauldronBehavior;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.ActionResult;
                    import net.minecraft.util.Hand;
                    import net.minecraft.util.hit.BlockHitResult;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(AbstractCauldronBlock.class)
                    public class CauldronInteractMixin {
                        @Inject(method = "onUse", at = @At("HEAD"), cancellable = true)
                        public void onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, Hand hand, BlockHitResult hit, CallbackInfoReturnable<ActionResult> cir) {
                            CauldronBehavior b = CauldronBehavior.CLEAN_SHULKER_BOX;
                            ItemStack stack = player.getStackInHand(hand);
                            cir.setReturnValue(b.interact(state, world, pos, player, hand, stack));
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/NoCodecMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.CarvedPumpkinBlock;
                    import net.minecraft.block.HorizontalFacingBlock;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(CarvedPumpkinBlock.class)
                    public class NoCodecMixin extends HorizontalFacingBlock {
                        protected NoCodecMixin(Settings settings) { super(settings); }
                    }
                """.trimIndent(),
                "com/synth/demo/ShulkerBreakMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.ShulkerBoxBlock;
                    import net.minecraft.block.entity.BlockEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(ShulkerBoxBlock.class)
                    public class ShulkerBreakMixin {
                        @Inject(method = "onBreak", at = @At(value = "INVOKE", target = "Lnet/minecraft/block/entity/BlockEntity;setStackNbt(Lnet/minecraft/item/ItemStack;)V"))
                        public void onBreak(World world, BlockPos pos, BlockState state, PlayerEntity player, CallbackInfo ci, BlockEntity be, ItemStack stack) {}
                    }
                """.trimIndent(),
                "com/synth/demo/SnowGolemDataMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.entity.data.TrackedData;
                    import net.minecraft.entity.passive.GolemEntity;
                    import net.minecraft.entity.passive.SnowGolemEntity;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(SnowGolemEntity.class)
                    public abstract class SnowGolemDataMixin extends GolemEntity {
                        private static TrackedData<Boolean> FLAG;
                        protected SnowGolemDataMixin(EntityType<? extends GolemEntity> t, World w) { super(t, w); }
                        @Inject(method = "initDataTracker", at = @At("TAIL"))
                        void onInit(CallbackInfo ci) {
                            this.dataTracker.startTracking(FLAG, false);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoBlockLootGen.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataOutput;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricBlockLootTableProvider;
                    public class DemoBlockLootGen extends FabricBlockLootTableProvider {
                        public DemoBlockLootGen(FabricDataOutput output) { super(output); }
                        @Override public void generate() {}
                    }
                """.trimIndent(),
                "com/synth/demo/DemoHud.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
                    import net.minecraft.client.gui.DrawContext;
                    public class DemoHud implements HudRenderCallback {
                        @Override
                        public void onHudRender(DrawContext ctx, float tickDelta) {
                            float d = tickDelta * 2.0F;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoConcreteMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.ConcretePowderBlock;
                    import org.spongepowered.asm.mixin.Final;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(ConcretePowderBlock.class)
                    public abstract class DemoConcreteMixin {
                        @Shadow @Final private BlockState hardenedState;
                        public BlockState fetch() { return hardenedState; }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val caSrc = proj.resolve("java/com/synth/demo/CauldronInteractMixin.java").readText()
        assertTrue(caSrc.contains("\"onUseWithItem\""), caSrc)
        assertTrue(caSrc.contains("cir.setReturnValue(b.interact(state, world, pos, player, hand, stack));"), caSrc)
        assertFalse(caSrc.contains("java.util.function.Function"), caSrc)

        val ncSrc = proj.resolve("java/com/synth/demo/NoCodecMixin.java").readText()
        assertFalse(ncSrc.contains("MODPORTER_CODEC"), ncSrc)
        assertTrue(ncSrc.contains("public abstract class NoCodecMixin"), ncSrc)

        val sbSrc = proj.resolve("java/com/synth/demo/ShulkerBreakMixin.java").readText()
        assertTrue(sbSrc.contains("CallbackInfoReturnable<BlockState> ci"), sbSrc)
        assertTrue(sbSrc.contains("Lnet/minecraft/item/ItemStack;applyComponentsFrom(Lnet/minecraft/component/ComponentMap;)V"), sbSrc)

        val sgSrc = proj.resolve("java/com/synth/demo/SnowGolemDataMixin.java").readText()
        assertTrue(sgSrc.contains("DataTracker.Builder builder, CallbackInfo ci"), sgSrc)
        assertTrue(sgSrc.contains("builder.add(FLAG, false);"), sgSrc)

        val lootSrc = proj.resolve("java/com/synth/demo/DemoBlockLootGen.java").readText()
        assertTrue(lootSrc.contains("CompletableFuture<net.minecraft.registry.RegistryWrapper.WrapperLookup> registryLookup"), lootSrc)
        assertTrue(lootSrc.contains("super(output, registryLookup);"), lootSrc)

        val hudSrc = proj.resolve("java/com/synth/demo/DemoHud.java").readText()
        assertTrue(hudSrc.contains("onHudRender(DrawContext ctx, RenderTickCounter tickDelta)"), hudSrc)
        assertTrue(hudSrc.contains("tickDelta.getTickDelta(true) * 2.0F"), hudSrc)

        val cpSrc = proj.resolve("java/com/synth/demo/DemoConcreteMixin.java").readText()
        assertTrue(cpSrc.contains("private Block hardenedState;"), cpSrc)
        assertTrue(cpSrc.contains("return hardenedState.getDefaultState();"), cpSrc)

        // Negatives: startTracking outside initDataTracker + mutable ConcretePowderBlock.hardenedState + mutated HudRenderCallback tickDelta
        val badProj = tempDir.resolve("wave8b-neg")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadStartTrackingMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.entity.data.TrackedData;
                    import net.minecraft.entity.mob.HostileEntity;
                    import net.minecraft.entity.mob.ZombieEntity;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ZombieEntity.class)
                    public abstract class BadStartTrackingMixin extends HostileEntity {
                        private static TrackedData<Boolean> FLAG;
                        protected BadStartTrackingMixin(EntityType<? extends HostileEntity> t, World w) { super(t, w); }
                        private void initCustomGoals() {
                            this.dataTracker.startTracking(FLAG, false);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/BadHud.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
                    import net.minecraft.client.gui.DrawContext;
                    public class BadHud implements HudRenderCallback {
                        @Override
                        public void onHudRender(DrawContext ctx, float tickDelta) {
                            tickDelta = 1.0F;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/BadConcreteMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.ConcretePowderBlock;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Mutable;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(ConcretePowderBlock.class)
                    public abstract class BadConcreteMixin {
                        @Shadow @Mutable private BlockState hardenedState;
                    }
                """.trimIndent(),
                "com/synth/demo/BadOnBreakCancelMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.ShulkerBoxBlock;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(ShulkerBoxBlock.class)
                    public class BadOnBreakCancelMixin {
                        @Inject(method = "onBreak", at = @At(value = "INVOKE", target = "Lnet/minecraft/block/entity/BlockEntity;setStackNbt(Lnet/minecraft/item/ItemStack;)V"), cancellable = true)
                        public void onBreak(World world, BlockPos pos, BlockState state, PlayerEntity player, CallbackInfo ci) {
                            ci.cancel();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.entity-data-tracker" }, "Expected startTracking refusal: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.hud-render-callback" }, "Expected HudRenderCallback refusal: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.concrete-powder-shadow" }, "Expected ConcretePowderBlock shadow refusal: ${rBad.refusals}")
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.block-on-break-mixin" }, "Expected onBreak cancel refusal: ${rBad.refusals}")
        assertTrue(badProj.resolve("java/com/synth/demo/BadOnBreakCancelMixin.java").readText().contains("setStackNbt"), "Refused onBreak mixin must remain untouched on disk")
    }

    @Test
    fun `migrates recipe JSON result_id for custom ShapedRecipe serializers delegated to ShapedRecipe_Serializer_CODEC while leaving unrelated custom recipes untouched`() {
        val proj = tempDir.resolve("wave8-custom-shaped-json")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/CustomShaped.java" to """
                    package com.synth.demo;
                    import com.google.gson.JsonObject;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.recipe.Ingredient;
                    import net.minecraft.recipe.RecipeSerializer;
                    import net.minecraft.recipe.ShapedRecipe;
                    import net.minecraft.recipe.book.CraftingRecipeCategory;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.collection.DefaultedList;
                    public class CustomShaped extends ShapedRecipe {
                        public CustomShaped(Identifier id, String group, CraftingRecipeCategory cat, int w, int h, DefaultedList<Ingredient> input, ItemStack out, boolean notif) {
                            super(id, group, cat, w, h, input, out, notif);
                        }
                        public static class Serializer implements RecipeSerializer<CustomShaped> {
                            @Override public CustomShaped read(Identifier id, JsonObject json) { return null; }
                            @Override public CustomShaped read(Identifier id, PacketByteBuf buf) { return null; }
                            @Override public void write(PacketByteBuf buf, CustomShaped recipe) {}
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ModSerializers.java" to """
                    package com.synth.demo;
                    import net.minecraft.recipe.Recipe;
                    import net.minecraft.recipe.RecipeSerializer;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.registry.Registry;
                    import net.minecraft.util.Identifier;
                    public class ModSerializers {
                        public static final String MOD_ID = "demo";
                        private static <S extends RecipeSerializer<T>, T extends Recipe<?>> S register(String id, S ser) {
                            Identifier identifier = new Identifier(MOD_ID, id);
                            return Registry.register(Registries.RECIPE_SERIALIZER, identifier, ser);
                        }
                        public static final RecipeSerializer<CustomShaped> CUSTOM = register("custom_shaped", new CustomShaped.Serializer());
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "data/demo/recipes/my_shaped.json" to """
                    {
                      "type": "demo:custom_shaped",
                      "pattern": ["A"],
                      "key": { "A": { "item": "minecraft:stick" } },
                      "result": { "item": "minecraft:torch", "count": 2 }
                    }
                """.trimIndent(),
                "data/demo/recipes/unrelated_machine.json" to """
                    {
                      "type": "demo:unmigrated_machine",
                      "result": { "item": "minecraft:iron_ingot" }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val migratedJson = proj.resolve("resources/data/demo/recipe/my_shaped.json").readText()
        assertTrue(migratedJson.contains("\"id\": \"minecraft:torch\""), migratedJson)
        assertFalse(migratedJson.contains("\"item\": \"minecraft:torch\""), migratedJson)

        val untouchedJson = proj.resolve("resources/data/demo/recipe/unrelated_machine.json").readText()
        assertTrue(untouchedJson.contains("\"item\": \"minecraft:iron_ingot\""), untouchedJson)
        assertFalse(untouchedJson.contains("\"id\": \"minecraft:iron_ingot\""), untouchedJson)
    }

    @Test
    fun `migrates 1_20_1 container loot table set_contents and block_entity copy_nbt while refusing custom copy_nbt`() {
        val proj = tempDir.resolve("wave8-loot-table-pos")
        writeSyntheticProject(
            proj,
            mapOf("com/synth/demo/Empty.java" to "package com.synth.demo; public class Empty {}"),
            extraResources = mapOf(
                "data/demo/loot_tables/blocks/box.json" to """
                    {
                      "type": "minecraft:block",
                      "pools": [
                        {
                          "rolls": 1.0,
                          "entries": [
                            {
                              "type": "minecraft:item",
                              "name": "demo:box",
                              "functions": [
                                {
                                  "function": "minecraft:copy_nbt",
                                  "source": "block_entity",
                                  "ops": [
                                    { "source": "Lock", "target": "BlockEntityTag.Lock", "op": "replace" },
                                    { "source": "LootTable", "target": "BlockEntityTag.LootTable", "op": "replace" },
                                    { "source": "LootTableSeed", "target": "BlockEntityTag.LootTableSeed", "op": "replace" }
                                  ]
                                },
                                {
                                  "function": "minecraft:set_contents",
                                  "type": "minecraft:shulker_box",
                                  "entries": [{ "type": "minecraft:dynamic", "name": "minecraft:contents" }]
                                },
                                {
                                  "function": "minecraft:looting_enchant",
                                  "count": { "min": 0.0, "max": 1.0 }
                                }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                """.trimIndent(),
            ),
        )
        val r3 = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(null)).apply(proj)
        assertEquals(0, r3.errorCount, "Unexpected loot table errors: ${r3.refusals}")
        val outJson = proj.resolve("resources/data/demo/loot_table/blocks/box.json").readText()
        assertTrue(outJson.contains("\"function\": \"minecraft:copy_components\""), outJson)
        assertTrue(outJson.contains("\"minecraft:lock\""), outJson)
        assertTrue(outJson.contains("\"minecraft:container_loot\""), outJson)
        assertTrue(outJson.contains("\"component\": \"minecraft:container\""), outJson)
        assertTrue(outJson.contains("\"function\": \"minecraft:enchanted_count_increase\""), outJson)
        assertTrue(outJson.contains("\"enchantment\": \"minecraft:looting\""), outJson)
        assertFalse(outJson.contains("minecraft:looting_enchant"), outJson)
        assertFalse(outJson.contains("minecraft:copy_nbt"), outJson)
        assertFalse(outJson.contains("\"type\": \"minecraft:shulker_box\""), outJson)

        val badProj = tempDir.resolve("wave8-loot-table-neg")
        writeSyntheticProject(
            badProj,
            mapOf("com/synth/demo/Empty.java" to "package com.synth.demo; public class Empty {}"),
            extraResources = mapOf(
                "data/demo/loot_tables/blocks/custom.json" to """
                    {
                      "type": "minecraft:block",
                      "pools": [
                        {
                          "rolls": 1.0,
                          "entries": [
                            {
                              "type": "minecraft:item",
                              "name": "demo:custom",
                              "functions": [
                                {
                                  "function": "minecraft:copy_nbt",
                                  "source": "block_entity",
                                  "ops": [
                                    { "source": "CustomEnergy", "target": "BlockEntityTag.CustomEnergy", "op": "replace" }
                                  ]
                                }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.loot-table-schema" }, "Expected refusal on custom copy_nbt: ${rBad.refusals}")
    }

    @Test
    fun `retires dead TexturedRenderLayers addDefaultTextures mixin only when atlas JSON covers all emitted sprites and refuses uncovered sprites`() {
        val proj = tempDir.resolve("wave9-trl-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/ModLayers.java" to """
                    package com.synth.demo;
                    import java.util.LinkedHashMap;
                    import java.util.Map;
                    import net.minecraft.client.render.TexturedRenderLayers;
                    import net.minecraft.client.util.SpriteIdentifier;
                    import net.minecraft.util.Identifier;
                    public class ModLayers {
                        public static final Map<String, SpriteIdentifier> MAP = new LinkedHashMap<>();
                        public static SpriteIdentifier register(String ns, String mat) {
                            SpriteIdentifier id = makeId(ns, mat);
                            MAP.put(mat, id);
                            return id;
                        }
                        private static SpriteIdentifier makeId(String ns, String mat) {
                            Identifier tex = new Identifier(ns, "entity/custom_box/" + mat + "/box");
                            return new SpriteIdentifier(TexturedRenderLayers.SHULKER_BOXES_ATLAS_TEXTURE, tex);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/TrlMixin.java" to """
                    package com.synth.demo;
                    import java.util.function.Consumer;
                    import net.minecraft.client.render.TexturedRenderLayers;
                    import net.minecraft.client.util.SpriteIdentifier;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(TexturedRenderLayers.class)
                    public class TrlMixin {
                        @Inject(at = @At("HEAD"), method = "addDefaultTextures")
                        private static void addDefaultTextures(Consumer<SpriteIdentifier> adder, CallbackInfo info) {
                            for (String mat : ModLayers.MAP.keySet()) {
                                adder.accept(ModLayers.MAP.get(mat));
                            }
                        }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "demo.client.mixins.json" to """
                    {
                      "required": true,
                      "package": "com.synth.demo",
                      "compatibilityLevel": "JAVA_17",
                      "client": ["TrlMixin"]
                    }
                """.trimIndent(),
                "assets/minecraft/atlases/shulker_boxes.json" to """
                    {
                      "sources": [
                        { "type": "directory", "source": "entity/custom_box/copper", "prefix": "entity/custom_box/copper/" }
                      ]
                    }
                """.trimIndent(),
                "assets/demo/textures/entity/custom_box/copper/box.png" to "PNG",
            ),
        )
        proj.resolve("resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":["demo.client.mixins.json"],"depends":{"fabricloader":">=0.15.0","minecraft":"~1.20.1"}}"""
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")
        val trlSrc = proj.resolve("java/com/synth/demo/TrlMixin.java").readText()
        assertFalse(trlSrc.contains("addDefaultTextures"), trlSrc)
        val mixinCfg = proj.resolve("resources/demo.client.mixins.json").readText()
        assertFalse(mixinCfg.contains("TrlMixin"), mixinCfg)

        // Negative: missing atlas JSON coverage must refuse fail-closed!
        val badProj = tempDir.resolve("wave9-trl-neg")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/UncoveredTrlMixin.java" to """
                    package com.synth.demo;
                    import java.util.function.Consumer;
                    import net.minecraft.client.render.TexturedRenderLayers;
                    import net.minecraft.client.util.SpriteIdentifier;
                    import net.minecraft.util.Identifier;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(TexturedRenderLayers.class)
                    public class UncoveredTrlMixin {
                        @Inject(at = @At("HEAD"), method = "addDefaultTextures")
                        private static void addDefaultTextures(Consumer<SpriteIdentifier> adder, CallbackInfo info) {
                            adder.accept(new SpriteIdentifier(TexturedRenderLayers.CHEST_ATLAS_TEXTURE, new Identifier("demo", "entity/chest/missing")));
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.textured-render-layers-atlas" }, "Expected refusal on uncovered sprite: ${rBad.refusals}")
    }

    private fun snapshot(root: Path) = Files.walk(root).use { paths ->
        paths.toList().associate { path ->
            root.relativize(path).toString() to if (Files.isDirectory(path)) null else Files.readAllBytes(path).toList()
        }
    }

    private val auditRecipe = """{"type":"minecraft:crafting_shaped","pattern":["A"],"key":{"A":{"item":"minecraft:stick"}},"result":{"item":"minecraft:torch"}}"""
    private val auditJava = """package com.synth.demo; import net.minecraft.util.Identifier;
        class Sample { static final Identifier ID = new Identifier("demo", "good"); }"""

    @Test
    fun blockedRecipeAncestorPreservesProject() {
        val root = tempDir.resolve("blocked-recipe")
        writeSyntheticProject(root, mapOf("com/synth/demo/Sample.java" to auditJava), extraResources = mapOf(
            "data/demo/recipes/r1.json" to auditRecipe, "data/demo/recipe" to "owned by user",
        ))
        val before = snapshot(root)
        val ctx = Fabric1201SdkContext()
        assertEquals(0, Fabric1201GradleBuildPass(ctx).apply(root).errorCount)
        assertEquals(0, Fabric1201TypedApiPass(ctx).apply(root).errorCount)
        val result = Fabric1201ResourceAndValidationPass(ctx).apply(root)
        assertTrue(result.refusals.any { it.ruleId == "fabric.h1.datapack-singular-dirs" })
        assertEquals(before, snapshot(root))
    }

    @Test
    fun failedPublicationRestoresReplacedFilesAndRecipes() {
        val root = tempDir.resolve("stage-rollback").also { Files.createDirectories(it) }
        val src = root.resolve("recipes/r1.json")
        Files.createDirectories(src.parent)
        src.writeText(auditRecipe)
        val dst = root.resolve("recipe/r1.json")
        val existing = root.resolve("build.gradle")
        existing.writeText("before")
        val before = snapshot(root)
        val stage = Fabric1201SdkContext.StagedFs(root)
        stage.stageMove(src, dst)
        stage.stageWrite(dst, "converted")
        stage.stageWrite(existing, "after")
        stage.stageCleanupEmptyDir(src.parent)
        // Simulate read-only build.gradle blocking publication before any disk mutation.
        val posix = "posix" in root.fileSystem.supportedFileAttributeViews()
        if (posix) {
            Files.setPosixFilePermissions(existing, java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--"))
        } else {
            assertTrue(existing.toFile().setReadOnly())
        }
        try {
            kotlin.test.assertFailsWith<java.io.IOException> { stage.flush(root) }
            assertEquals(before, snapshot(root))
        } finally {
            if (posix) {
                Files.setPosixFilePermissions(existing, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
            } else {
                existing.toFile().setWritable(true)
            }
        }
    }

    @Test
    fun readOnlyGradlePropertiesDiscardsAndAllowsCleanRetryOnSharedTransactionPath() {
        val root = tempDir.resolve("f1201-readonly-props")
        writeSyntheticProject(
            root,
            mapOf("com/synth/demo/Sample.java" to auditJava.replace("\n", "\r\n")),
            extraResources = mapOf("data/demo/recipes/r1.json" to auditRecipe),
        )
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText().replace("\n", "\r\n"))
        val before = snapshot(root)
        val posix = "posix" in root.fileSystem.supportedFileAttributeViews()
        if (posix) {
            Files.setPosixFilePermissions(props, java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--"))
        } else {
            assertTrue(props.toFile().setReadOnly())
        }
        val route = requireNotNull(com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1"))
        val ctx = com.modporter.routes.MigrationContext(
            route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target),
            allowExperimental = true,
        )
        val pipeline = com.modporter.core.pipeline.Pipeline(
            Fabric1201ToFabric1211RulePackProvider().create(ctx, com.modporter.registry.PipelineOptions())
        )
        try {
            val failed = pipeline.run(root)
            assertEquals(com.modporter.core.pipeline.PublicationStatus.DISCARDED, failed.publication)
            assertEquals(0, failed.committedChanges)
            assertTrue(failed.plannedChanges > 0)
            assertTrue(failed.passResults.last().errors.any { "gradle.properties" in it }, failed.passResults.last().errors.toString())
            assertEquals(before, snapshot(root))
            assertFalse(Files.exists(root.resolve("resources/data/demo/recipe/r1.json")))
        } finally {
            if (posix) {
                Files.setPosixFilePermissions(props, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
            } else {
                props.toFile().setWritable(true)
            }
        }
        val retry = pipeline.run(root)
        assertEquals(0, retry.totalErrors, retry.passResults.flatMap { it.errors + it.refusals.map { r -> r.toString() } }.toString())
        assertEquals(com.modporter.core.pipeline.PublicationStatus.COMMITTED, retry.publication)
        assertEquals(retry.plannedChanges, retry.committedChanges)
        assertTrue(root.resolve("gradle.properties").readText().contains("minecraft_version=1.21.1"))
        assertTrue(root.resolve("resources/data/demo/recipe/r1.json").isRegularFile())
        assertFalse(Files.exists(root.resolve("resources/data/demo/recipes/r1.json")))
    }

    @Test
    fun concurrentExternalEditBetweenPlanningAndFlushIsNeverClobbered() {
        val root = tempDir.resolve("f1201-concurrent-edit")
        writeSyntheticProject(
            root,
            mapOf("com/synth/demo/Sample.java" to auditJava),
            extraResources = mapOf("data/demo/recipes/r1.json" to auditRecipe),
        )
        val java = root.resolve("java/com/synth/demo/Sample.java")
        val sdk = Fabric1201SdkContext()
        val p1 = Fabric1201GradleBuildPass(sdk).apply(root)
        val p2 = Fabric1201TypedApiPass(sdk).apply(root)
        assertEquals(0, p1.errorCount + p2.errorCount)
        val externalContent = java.readText() + "\n// concurrent external edit\n"
        java.writeText(externalContent)
        val p3 = Fabric1201ResourceAndValidationPass(sdk).apply(root)
        assertEquals(com.modporter.core.pipeline.PublicationStatus.DISCARDED, p3.publication)
        assertTrue(p3.errors.any { "concurrent modification" in it.lowercase() }, p3.errors.toString())
        assertEquals(externalContent, java.readText())
        assertFalse(Files.exists(root.resolve("resources/data/demo/recipe/r1.json")))
    }

    @Test
    fun correctedRetryPublishesWithSamePassesAndRoot() {
        for (early in listOf(10, 20)) {
            val root = tempDir.resolve("retry-$early")
            writeSyntheticProject(root, mapOf("com/synth/demo/Sample.java" to auditJava),
                extraResources = mapOf("data/demo/recipes/r1.json" to auditRecipe))
            val ctx = Fabric1201SdkContext()
            val passes = listOf(Fabric1201GradleBuildPass(ctx), Fabric1201TypedApiPass(ctx), Fabric1201ResourceAndValidationPass(ctx))
            val java = root.resolve("java/com/synth/demo/Sample.java")
            val file = if (early == 10) root.resolve("build.gradle") else java
            val original = file.readText()
            file.writeText(original + if (early == 10) "\nmappings loom.officialMojangMappings()\n" else "\nclass Broken {")
            val before = snapshot(root)
            val first = passes.associate { it.order to it.apply(root) }
            assertTrue(first.getValue(early).errorCount > 0)
            assertEquals(before, snapshot(root))
            assertFalse(ctx.isBlocked(root))
            file.writeText(original)
            for (pass in passes) {
                val result = pass.apply(root)
                assertEquals(0, result.errorCount, result.refusals.toString())
            }
            assertTrue(root.resolve("gradle.properties").readText().contains("minecraft_version=1.21.1"))
            assertTrue(java.readText().contains("""Identifier.of("demo", "good")"""))
            assertTrue(root.resolve("resources/data/demo/recipe/r1.json").readText().contains("\"id\": \"minecraft:torch\""))
            assertFalse(Files.exists(root.resolve("resources/data/demo/recipes/r1.json")))
            assertTrue(ctx.generatedJava(root).isEmpty() && ctx.generatedResources(root).isEmpty())
        }
    }

    private fun assertTypedRefusal(label: String, rule: String, source: String, resources: Map<String, String> = emptyMap()) {
        val root = tempDir.resolve(label)
        writeSyntheticProject(root, mapOf("com/synth/demo/Sample.java" to source), extraResources = resources)
        val before = snapshot(root)
        val result = Fabric1201TypedApiPass(Fabric1201SdkContext()).apply(root)
        assertTrue(result.refusals.any { it.ruleId == "fabric.h1.$rule" }, "$label: ${result.refusals}")
        assertEquals(before, snapshot(root), label)
    }

    @Test
    fun atlasRetirementRejectsSideEffectsAndMultipleSelectors() {
        val loop = "for (String k : Layers.MAP.keySet()) { adder.accept(Layers.MAP.get(k)); }"
        val selector = "\"addDefaultTextures\""
        fun fixture(body: String, target: String) = """
            package com.synth.demo;
            import java.util.function.Consumer;
            import java.util.Map;
            import java.util.LinkedHashMap;
            import net.minecraft.client.render.TexturedRenderLayers;
            import net.minecraft.client.util.SpriteIdentifier;
            import net.minecraft.util.Identifier;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            class Layers {
                static final Map<String, SpriteIdentifier> MAP = new LinkedHashMap<>();
                static { MAP.put("box", new SpriteIdentifier(TexturedRenderLayers.CHEST_ATLAS_TEXTURE, new Identifier("demo", "box"))); }
            }
            class Metrics { static int count; static int recordLoad() { return ++count; } }
            @Mixin(TexturedRenderLayers.class)
            class Sample {
                @Inject(method = $target, at = @At("HEAD"))
                private static void load(Consumer<SpriteIdentifier> adder, CallbackInfo info) { $body }
            }
        """.trimIndent()
        val atlas = mapOf("assets/minecraft/atlases/chests.json" to """{"sources":[{"type":"single","resource":"demo:box"}]}""")
        val good = tempDir.resolve("atlas-control")
        writeSyntheticProject(good, mapOf("com/synth/demo/Sample.java" to fixture(loop, selector)), extraResources = atlas)
        val typedSdk = Fabric1201SdkContext()
        val result = Fabric1201TypedApiPass(typedSdk).apply(good)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertFalse(typedSdk.staging(good).readText(good.resolve("java/com/synth/demo/Sample.java")).contains("addDefaultTextures"))
        for ((i, body) in listOf(
            "int n = Metrics.recordLoad(); $loop",
            "if (Metrics.recordLoad() > 0) { $loop }",
            "for (int i = Metrics.recordLoad(); i < 2; i++) { $loop }",
            loop.replace("Layers.MAP.keySet()", "Metrics.recordLoad() > 0 ? Layers.MAP.keySet() : Layers.MAP.keySet()"),
            loop.replace("get(k)", "get(Metrics.recordLoad())"),
        ).withIndex()) {
            assertTypedRefusal("atlas-effects-$i", "textured-render-layers-atlas", fixture(body, selector), atlas)
        }
        assertTypedRefusal("atlas-selectors", "textured-render-layers-atlas", fixture(loop, "{$selector, \"other\"}"), atlas)
    }

    @Test
    fun removedSuperArgumentsRequireExactForwarding() {
        for ((index, args) in listOf("w,d,r,data,record(nbt)", "w,d,r,use(nbt),nbt", "w,d,r,data,null").withIndex()) {
            assertTypedRefusal("mob-$index", "mob-initialize-mixin", """
                package com.synth.demo;
                import net.minecraft.entity.mob.MobEntity;
                import net.minecraft.entity.EntityData;
                import net.minecraft.entity.SpawnReason;
                import net.minecraft.nbt.NbtCompound;
                import net.minecraft.world.LocalDifficulty;
                import net.minecraft.world.ServerWorldAccess;
                abstract class Sample extends MobEntity {
                    int calls;
                    NbtCompound record(NbtCompound tag) { calls++; return tag; }
                    EntityData use(NbtCompound tag) { calls++; return null; }
                    @Override public EntityData initialize(ServerWorldAccess w, LocalDifficulty d, SpawnReason r, EntityData data, NbtCompound nbt) {
                        return super.initialize($args);
                    }
                }
            """.trimIndent())
        }
        for ((index, args) in listOf("state,world,probePos(),type", "read(pos),world,pos,type", "state,world,null,type").withIndex()) {
            assertTypedRefusal("path-$index", "block-pathfinding-api", """
                package com.synth.demo;
                import net.minecraft.block.Block;
                import net.minecraft.block.BlockState;
                import net.minecraft.world.BlockView;
                import net.minecraft.util.math.BlockPos;
                import net.minecraft.entity.ai.pathing.NavigationType;
                class Sample extends Block {
                    int calls;
                    BlockPos probePos() { calls++; return null; }
                    BlockState read(BlockPos p) { calls++; return null; }
                    @Override public boolean canPathfindThrough(BlockState state, BlockView world, BlockPos pos, NavigationType type) {
                        return super.canPathfindThrough($args);
                    }
                }
            """.trimIndent())
        }
    }

    @Test
    fun linkSwapRejectsFieldAndMutatingFactory() {
        for (url in listOf("this.url", "url")) {
            assertTypedRefusal("link-$url", "confirm-link-screen", """
                package com.synth.demo;
                import net.minecraft.client.gui.screen.Screen;
                import net.minecraft.client.gui.screen.ConfirmLinkScreen;
                class Sample {
                    String url = "old";
                    Screen chooseScreen() { this.url = "changed"; return null; }
                    Object open() { return ConfirmLinkScreen.opening($url, chooseScreen(), true); }
                }
            """.trimIndent())
        }
    }

    @Test
    fun miningLevelRejectsReassignmentAndAmbiguousOverloads() {
        fun fixture(entry: String, constructors: String) = """
            package com.synth.demo;
            import net.minecraft.item.ToolMaterial;
            enum Sample implements ToolMaterial {
                TEST($entry);
                private final int miningLevel;
                $constructors
                @Override public int getMiningLevel() { return this.miningLevel; }
            }
        """.trimIndent()
        for ((index, mutation) in listOf("raw += 10;", "raw++;", "raw = 5;").withIndex()) {
            assertTypedRefusal("level-$index", "tool-material-api",
                fixture("4", "Sample(int raw) { $mutation this.miningLevel = raw; }"))
        }
        assertTypedRefusal("ambiguous", "tool-material-api", fixture("1, 2", """
            Sample(int raw, long other) { this.miningLevel = raw; }
            Sample(long other, int raw) { this.miningLevel = raw; }
        """))
        assertTypedRefusal("selected", "tool-material-api", fixture("1, 20", """
            Sample(int raw, long other) { this.miningLevel = raw; }
            Sample(int other, int raw) { this.miningLevel = raw; }
        """))
    }

    @Test
    fun `enforces intra-pass and cross-pass atomic staged writes across Passes 10 20 30 on refusal and flushes cleanly on success`() {
        // 1. Cross-pass refusal in Pass 30 (pack.mcmeta overlays) must leave ALL Pass 10 + Pass 20 + Pass 30 files untouched on disk!
        val atomicRefuse = tempDir.resolve("wave9-atomic-refuse")
        writeSyntheticProject(
            atomicRefuse,
            mapOf(
                "com/synth/demo/GoodId.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.Identifier;
                    public class GoodId {
                        public static final Identifier ID = new Identifier("demo", "good");
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":15,"description":"x"},"overlays":{"entries":[]}}""",
                "data/demo/recipes/r1.json" to """{"type":"minecraft:crafting_shaped","pattern":["A"],"key":{"A":{"item":"minecraft:stick"}},"result":{"item":"minecraft:torch"}}""",
            ),
        )
        val buildBefore = atomicRefuse.resolve("build.gradle").readText()
        val propsBefore = atomicRefuse.resolve("gradle.properties").readText()
        val javaBefore = atomicRefuse.resolve("java/com/synth/demo/GoodId.java").readText()
        val fmjBefore = atomicRefuse.resolve("resources/fabric.mod.json").readText()

        val deferCtx = Fabric1201SdkContext(null)
        val p1 = Fabric1201GradleBuildPass(deferCtx).apply(atomicRefuse)
        val p2 = Fabric1201TypedApiPass(deferCtx).apply(atomicRefuse)
        val p3 = Fabric1201ResourceAndValidationPass(deferCtx).apply(atomicRefuse)
        assertEquals(0, p1.errorCount)
        assertEquals(0, p2.errorCount)
        assertTrue(p3.errorCount > 0, "Expected pack.mcmeta overlays refusal in Pass 30")
        // Verify ZERO disk mutations occurred across ALL 3 passes!
        assertEquals(buildBefore, atomicRefuse.resolve("build.gradle").readText())
        assertEquals(propsBefore, atomicRefuse.resolve("gradle.properties").readText())
        assertEquals(javaBefore, atomicRefuse.resolve("java/com/synth/demo/GoodId.java").readText())
        assertEquals(fmjBefore, atomicRefuse.resolve("resources/fabric.mod.json").readText())
        assertTrue(atomicRefuse.resolve("resources/data/demo/recipes/r1.json").isRegularFile())
        assertFalse(atomicRefuse.resolve("resources/data/demo/recipe/r1.json").isRegularFile())

        // 2. Cross-pass happy path (0 refusals) flushes ALL 3 passes atomically at end of Pass 30
        val atomicOk = tempDir.resolve("wave9-atomic-ok")
        writeSyntheticProject(
            atomicOk,
            mapOf(
                "com/synth/demo/GoodId.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.Identifier;
                    public class GoodId {
                        public static final Identifier ID = new Identifier("demo", "good");
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "data/demo/recipes/r1.json" to """{"type":"minecraft:crafting_shaped","pattern":["A"],"key":{"A":{"item":"minecraft:stick"}},"result":{"item":"minecraft:torch"}}""",
            ),
        )
        val okCtx = Fabric1201SdkContext(null)
        assertEquals(0, Fabric1201GradleBuildPass(okCtx).apply(atomicOk).errorCount)
        assertEquals(0, Fabric1201TypedApiPass(okCtx).apply(atomicOk).errorCount)
        // Before Pass 30 runs, Pass 10 & Pass 20 writes are still staged (not yet flushed)
        assertTrue(atomicOk.resolve("java/com/synth/demo/GoodId.java").readText().contains("new Identifier"))
        assertEquals(0, Fabric1201ResourceAndValidationPass(okCtx).apply(atomicOk).errorCount)
        assertTrue(atomicOk.resolve("java/com/synth/demo/GoodId.java").readText().contains("Identifier.of(\"demo\", \"good\")"))
        assertTrue(atomicOk.resolve("gradle.properties").readText().contains("minecraft_version=1.21.1"))
        assertTrue(atomicOk.resolve("resources/data/demo/recipe/r1.json").readText().contains("\"id\": \"minecraft:torch\""))
        assertFalse(atomicOk.resolve("resources/data/demo/recipes/r1.json").isRegularFile())
    }

    @Test
    fun `hardens recipe-codec-api against Gson custom keys, non-literal keys, extra PacketByteBuf fields, and escaped RecipeInputInventory plus emits nested FQN`() {
        // Positive: nested Outer.SubRecipe emits Outer.SubRecipe FQN
        val pos = tempDir.resolve("wave9-recipe-nested")
        writeSyntheticProject(
            pos,
            mapOf(
                "com/synth/demo/Outer.java" to """
                    package com.synth.demo;
                    import com.google.gson.JsonObject;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.recipe.Ingredient;
                    import net.minecraft.recipe.RecipeSerializer;
                    import net.minecraft.recipe.ShapedRecipe;
                    import net.minecraft.recipe.book.CraftingRecipeCategory;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.JsonHelper;
                    import net.minecraft.util.collection.DefaultedList;
                    public class Outer {
                        public static class SubRecipe extends ShapedRecipe {
                            public SubRecipe(Identifier id, String g, CraftingRecipeCategory c, int w, int h, DefaultedList<Ingredient> in, ItemStack out, boolean n) {
                                super(id, g, c, w, h, in, out, n);
                            }
                        }
                        public static class Ser implements RecipeSerializer<Outer.SubRecipe> {
                            @Override public Outer.SubRecipe read(Identifier id, JsonObject json) {
                                String g = JsonHelper.getString(json, "group", "");
                                return null;
                            }
                            @Override public Outer.SubRecipe read(Identifier id, PacketByteBuf buf) { return null; }
                            @Override public void write(PacketByteBuf buf, Outer.SubRecipe r) {}
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val rPos = Fabric1201TypedApiPass(typedSdk).apply(pos)
        assertEquals(0, rPos.errorCount, "Unexpected errors: ${rPos.refusals}")
        val outerSrc = typedSdk.staging(pos).readText(pos.resolve("java/com/synth/demo/Outer.java"))
        assertTrue(outerSrc.contains("MapCodec<com.synth.demo.Outer.SubRecipe> CODEC"), outerSrc)
        assertTrue(outerSrc.contains("new com.synth.demo.Outer.SubRecipe("), outerSrc)

        // Negatives: Gson json.get("extra"), JsonHelper.hasBoolean(json, "extra"), extra buf.readInt(), escaped RecipeInputInventory
        val neg = tempDir.resolve("wave9-recipe-neg")
        writeSyntheticProject(
            neg,
            mapOf(
                "com/synth/demo/BadGsonRecipe.java" to """
                    package com.synth.demo;
                    import com.google.gson.JsonObject;
                    import net.minecraft.inventory.Inventory;
                    import net.minecraft.inventory.RecipeInputInventory;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.recipe.Ingredient;
                    import net.minecraft.recipe.RecipeSerializer;
                    import net.minecraft.recipe.ShapedRecipe;
                    import net.minecraft.recipe.book.CraftingRecipeCategory;
                    import net.minecraft.registry.DynamicRegistryManager;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.collection.DefaultedList;
                    public class BadGsonRecipe extends ShapedRecipe {
                        public BadGsonRecipe(Identifier id, String g, CraftingRecipeCategory c, int w, int h, DefaultedList<Ingredient> in, ItemStack out, boolean n) {
                            super(id, g, c, w, h, in, out, n);
                        }
                        private static void helper(Inventory inv) {}
                        @Override
                        public ItemStack craft(RecipeInputInventory inv, DynamicRegistryManager reg) {
                            helper(inv);
                            return ItemStack.EMPTY;
                        }
                        public static class Ser implements RecipeSerializer<BadGsonRecipe> {
                            @Override public BadGsonRecipe read(Identifier id, JsonObject json) {
                                boolean f = json.has("custom_flag");
                                return null;
                            }
                            @Override public BadGsonRecipe read(Identifier id, PacketByteBuf buf) {
                                int extra = buf.readInt();
                                return null;
                            }
                            @Override public void write(PacketByteBuf buf, BadGsonRecipe r) {
                                buf.writeInt(1);
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(neg)
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.recipe-codec-api" } >= 2, "Expected refusals for escaped inv + custom Gson/PacketByteBuf: ${rNeg.refusals}")
    }

    @Test
    fun `migrates TameableEntity setTamed, Item getFoodComponent, TintableAnimalModel setColorMultiplier, 5-arg MobEntity initialize, and client mixin relocation while refusing private WolfEntity setCollarColor`() {
        val proj = tempDir.resolve("wave9-wolf-client-reloc")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/WolfHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.entity.model.WolfEntityModel;
                    import net.minecraft.entity.EntityData;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.entity.SpawnReason;
                    import net.minecraft.entity.passive.TameableEntity;
                    import net.minecraft.entity.passive.WolfEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.world.LocalDifficulty;
                    import net.minecraft.world.ServerWorldAccess;
                    import net.minecraft.world.World;
                    public abstract class WolfHelper extends TameableEntity {
                        protected WolfHelper(EntityType<? extends TameableEntity> t, World w) { super(t, w); }
                        public int foodNutrition(Item item) {
                            return item.getFoodComponent().getHunger();
                        }
                        public void tameNow(WolfEntity w) {
                            w.setTamed(true);
                        }
                        public void tint(WolfEntityModel<WolfEntity> m, float h) {
                            m.setColorMultiplier(h, h, h);
                        }
                        @Override
                        public EntityData initialize(ServerWorldAccess world, LocalDifficulty difficulty, SpawnReason spawnReason, EntityData entityData, NbtCompound entityNbt) {
                            return super.initialize(world, difficulty, spawnReason, entityData, entityNbt);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ClientOnlyMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.entity.feature.SnowmanPumpkinFeatureRenderer;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(SnowmanPumpkinFeatureRenderer.class)
                    public class ClientOnlyMixin {}
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "demo.mixins.json" to """
                    {
                      "required": true,
                      "package": "com.synth.demo",
                      "compatibilityLevel": "JAVA_17",
                      "mixins": ["ClientOnlyMixin"],
                      "client": []
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":["demo.mixins.json"],"depends":{"fabricloader":">=0.15.0","minecraft":"~1.20.1"}}"""
        )
        val ctx = Fabric1201SdkContext(null)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val whSrc = proj.resolve("java/com/synth/demo/WolfHelper.java").readText()
        assertTrue(whSrc.contains("item.getComponents().get(DataComponentTypes.FOOD).nutrition()"), whSrc)
        assertTrue(whSrc.contains("w.setTamed(true, true)"), whSrc)
        assertTrue(whSrc.contains("m.setColorMultiplier(net.minecraft.util.math.ColorHelper.Argb.fromFloats(1.0F, h, h, h))"), whSrc)
        assertTrue(whSrc.contains("super.initialize(world, difficulty, spawnReason, entityData)"), whSrc)
        assertFalse(whSrc.contains("NbtCompound entityNbt"), whSrc)

        val mCfg = proj.resolve("resources/demo.mixins.json").readText()
        val mJson = kotlinx.serialization.json.Json.parseToJsonElement(mCfg) as kotlinx.serialization.json.JsonObject
        val commonMixins = (mJson["mixins"] as? kotlinx.serialization.json.JsonArray)?.map { it.toString() } ?: emptyList()
        val clientMixins = (mJson["client"] as? kotlinx.serialization.json.JsonArray)?.map { it.toString() } ?: emptyList()
        assertTrue(commonMixins.isEmpty() && clientMixins.contains("\"ClientOnlyMixin\""), mCfg)

        // Negative: external WolfEntity.setCollarColor (private in 1.21.1) must refuse fail-closed
        val badWolf = tempDir.resolve("wave9-wolf-neg")
        writeSyntheticProject(
            badWolf,
            mapOf(
                "com/synth/demo/BadWolfCollar.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.passive.WolfEntity;
                    import net.minecraft.util.DyeColor;
                    public class BadWolfCollar {
                        public void dye(WolfEntity wolf) {
                            wolf.setCollarColor(DyeColor.BLUE);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(badWolf)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.tameable-wolf-api" }, "Expected refusal on private WolfEntity.setCollarColor: ${rBad.refusals}")
    }

    @Test
    fun `migrates NbtIo readCompressed, StructureProcessorType MapCodec, AbstractBlock canPathfindThrough, ConfirmLinkScreen opening, subproject archivesBaseName, and mixed array minecraft depends with strict refusals`() {
        val proj = tempDir.resolve("wave9b-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/TowerHelper.java" to """
                    package com.synth.demo;
                    import com.mojang.serialization.Codec;
                    import java.io.File;
                    import java.io.InputStream;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.gui.screen.ConfirmLinkScreen;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.entity.ai.pathing.NavigationType;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.nbt.NbtIo;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.registry.Registry;
                    import net.minecraft.structure.processor.StructureProcessor;
                    import net.minecraft.structure.processor.StructureProcessorType;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.BlockView;
                    public class TowerHelper extends Block {
                        public static final TowerHelper INSTANCE = new TowerHelper(Settings.create());
                        public static final Codec<StructureProcessor> CODEC = Codec.unit(() -> null);
                        public TowerHelper(Settings s) { super(s); }
                        public NbtCompound loadStream(InputStream in) throws Exception { return NbtIo.readCompressed(in); }
                        public NbtCompound loadFile(File f) throws Exception { return NbtIo.readCompressed(f); }
                        public void reg() {
                            Registry.register(Registries.STRUCTURE_PROCESSOR, new Identifier("demo", "proc"), (StructureProcessorType<StructureProcessor>) () -> CODEC);
                        }
                        @Override
                        public boolean canPathfindThrough(BlockState state, BlockView world, BlockPos pos, NavigationType type) {
                            return super.canPathfindThrough(state, world, pos, type);
                        }
                        public static class MyScreen extends Screen {
                            public MyScreen() { super(Text.empty()); }
                            public Object link() { return ConfirmLinkScreen.opening("https://example.org", this, true); }
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("settings.gradle").writeText("rootProject.name = 'demo'\ninclude 'api'\n")
        Files.createDirectories(proj.resolve("api"))
        proj.resolve("api/build.gradle").writeText("archivesBaseName = project.archives_base_name + '-api'\n")
        proj.resolve("resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.15.0","minecraft":["1.19.4","1.20.x"]}}"""
        )

        val ctx = Fabric1201SdkContext(null)
        val r1 = Fabric1201GradleBuildPass(ctx).apply(proj)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r1.errorCount, "Gradle errors: ${r1.refusals}")
        assertEquals(0, r2.errorCount, "Typed API errors: ${r2.refusals}")
        assertEquals(0, r3.errorCount, "Resource errors: ${r3.refusals}")

        val src = proj.resolve("java/com/synth/demo/TowerHelper.java").readText()
        assertTrue(src.contains("NbtIo.readCompressed(in, net.minecraft.nbt.NbtSizeTracker.ofUnlimitedBytes())"), src)
        assertTrue(src.contains("NbtIo.readCompressed(f.toPath(), net.minecraft.nbt.NbtSizeTracker.ofUnlimitedBytes())"), src)
        assertTrue(src.contains("MapCodec<StructureProcessor> CODEC = com.mojang.serialization.MapCodec.unit("), src)
        assertTrue(src.contains("canPathfindThrough(BlockState state, NavigationType type)"), src)
        assertTrue(src.contains("super.canPathfindThrough(state, type)"), src)
        assertTrue(src.contains("ConfirmLinkScreen.opening(this, \"https://example.org\", true)"), src)
        assertTrue(proj.resolve("api/build.gradle").readText().contains("base { archivesName = project.archives_base_name + '-api' }"))
        assertTrue(proj.resolve("resources/fabric.mod.json").readText().contains("\"minecraft\": \"~1.21.1\""))

        // Negatives: canPathfindThrough reading pos, side-effectful ConfirmLinkScreen args, and unproven NbtIo arg must refuse
        val negProj = tempDir.resolve("wave9b-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/BadBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.gui.screen.ConfirmLinkScreen;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.entity.ai.pathing.NavigationType;
                    import net.minecraft.nbt.NbtIo;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.BlockView;
                    public class BadBlock extends Block {
                        public BadBlock(Settings s) { super(s); }
                        @Override
                        public boolean canPathfindThrough(BlockState state, BlockView world, BlockPos pos, NavigationType type) {
                            return pos.getY() > 0;
                        }
                        public String url() { return "https://example.org"; }
                        public Screen scr() { return null; }
                        public Object badLink() { return ConfirmLinkScreen.opening(url(), scr(), false); }
                        public void badNbt(Object unknown) throws Exception { NbtIo.readCompressed(unknown); }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.block-pathfinding-api" }, "Expected refusal when pos is read: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.confirm-link-screen" }, "Expected refusal on side-effectful swap: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.nbt-io-size-tracker" }, "Expected refusal on unproven NbtIo arg: ${rNeg.refusals}")
    }

    @Test
    fun `fails closed via mixin-shadow-validation when @Shadow method descriptor changed between 1_20_1 and 1_21_1 SDK while allowing unchanged shadows`() {
        val lockDir = tempDir.resolve("wave9b-shadow-sdk").also { Files.createDirectories(it) }
        fun sha256Hex(p: Path): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        fun makeClassJar(jarPath: Path, methodSig: String): Path {
            val pool = javassist.ClassPool(true)
            val ct = pool.makeClass("net.minecraft.client.gui.hud.InGameHud")
            ct.addMethod(javassist.CtNewMethod.make("public void tick() {}", ct))
            ct.addMethod(javassist.CtNewMethod.make(methodSig, ct))
            val bytes = ct.toBytecode()
            ct.detach()
            java.util.jar.JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/client/gui/hud/InGameHud.class"))
                jos.write(bytes)
                jos.closeEntry()
            }
            return jarPath
        }
        val srcJar = makeClassJar(lockDir.resolve("source.jar"), "protected void renderHotbarItem(int x, float delta) {}")
        val tgtJar = makeClassJar(lockDir.resolve("target.jar"), "protected void renderHotbarItem(int x, double tickCounter) {}")
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.20.1-to-fabric-1.21.1",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val mCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val sdkPair = com.modporter.registry.SdkPair.resolve(lockFile, mCtx)!!

        // Positive: unchanged @Shadow tick() passes cleanly
        val okProj = tempDir.resolve("wave9b-shadow-ok")
        writeSyntheticProject(
            okProj,
            mapOf(
                "com/synth/demo/GoodHudMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(InGameHud.class)
                    public abstract class GoodHudMixin {
                        @Shadow public abstract void tick();
                    }
                """.trimIndent(),
            ),
        )
        val rOk = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(sdkPair)).apply(okProj)
        assertEquals(0, rOk.errorCount, "Unchanged @Shadow should pass: ${rOk.refusals}")

        // Negative: stale 1.20.1 @Shadow renderHotbarItem(int, float) must refuse fail-closed
        val badProj = tempDir.resolve("wave9b-shadow-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadHudMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(InGameHud.class)
                    public abstract class BadHudMixin {
                        @Shadow protected abstract void renderHotbarItem(int x, float delta);
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(sdkPair)).apply(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.h1.mixin-shadow-validation" }, "Expected stale @Shadow refusal: ${rBad.refusals}")
    }

    @Test
    fun `migrates pure-Fabric subproject Java plus fabric_mod_json and 1_20_1 advancement display_icon_item while refusing legacy icon_nbt`() {
        val proj = tempDir.resolve("wave9c-subproj-adv")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/RootMod.java" to "package com.synth.demo; import net.minecraft.util.Identifier; public class RootMod { public static final Identifier ID = new Identifier(\"demo\", \"root\"); }",
            ),
            extraResources = mapOf(
                "data/demo/advancements/root.json" to """{"display":{"icon":{"item":"minecraft:lodestone"},"title":"Root"},"criteria":{"tick":{"trigger":"minecraft:tick"}}}""",
            ),
        )
        proj.resolve("settings.gradle").writeText("rootProject.name = 'demo'\ninclude 'api'\n")
        val apiJava = proj.resolve("api/src/main/java/com/synth/demo/api/ApiUtil.java")
        Files.createDirectories(apiJava.parent)
        apiJava.writeText("package com.synth.demo.api; import net.minecraft.util.Identifier; public class ApiUtil { public static Identifier id(String p) { return new Identifier(\"demo\", p); } }\n")
        val apiFmj = proj.resolve("api/src/main/resources/fabric.mod.json")
        Files.createDirectories(apiFmj.parent)
        apiFmj.writeText("""{"schemaVersion":1,"id":"demo-api","version":"1.0.0","depends":{"fabricloader":">=0.14.0","minecraft":"1.20.1"}}""")

        val ctx = Fabric1201SdkContext(null)
        val r1 = Fabric1201GradleBuildPass(ctx).apply(proj)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r1.errorCount + r2.errorCount + r3.errorCount, "Unexpected errors: ${r1.refusals + r2.refusals + r3.refusals}")

        assertTrue(apiJava.readText().contains("Identifier.of(\"demo\", p)"), apiJava.readText())
        assertTrue(apiFmj.readText().contains("\"minecraft\": \"~1.21.1\""), apiFmj.readText())
        val movedAdv = proj.resolve("resources/data/demo/advancement/root.json")
        assertTrue(Files.isRegularFile(movedAdv), "Expected advancements/ -> advancement/ rename")
        val advText = movedAdv.readText()
        assertTrue(advText.contains("\"id\": \"minecraft:lodestone\"") && !advText.contains("\"item\""), advText)

        // Negative: advancement display.icon.nbt must refuse fail-closed
        val negAdv = tempDir.resolve("wave9c-adv-neg")
        writeSyntheticProject(
            negAdv,
            mapOf("com/synth/demo/Noop.java" to "package com.synth.demo; public class Noop {}"),
            extraResources = mapOf(
                "data/demo/advancements/bad.json" to """{"display":{"icon":{"item":"minecraft:diamond_sword","nbt":"{Damage:1}"},"title":"Bad"},"criteria":{"tick":{"trigger":"minecraft:tick"}}}""",
            ),
        )
        val rNeg = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(null)).apply(negAdv)
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.advancement-json-schema" }, "Expected advancement icon.nbt refusal: ${rNeg.refusals}")
    }

    @Test
    fun `migrates ToolMaterial getInverseTag, fresh Item_Settings maxDamageIfAbsent, VertexConsumer next, and Item isSuitableFor while refusing unsafe shapes`() {
        val proj = tempDir.resolve("wave10a-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoMaterials.java" to """
                    package com.synth.demo;
                    import net.minecraft.item.ToolMaterial;
                    import net.minecraft.recipe.Ingredient;
                    public enum DemoMaterials implements ToolMaterial {
                        WOOD(0, 59), STONE(1, 131), IRON(2, 250), DIAMOND(3, 1561), NETHERITE(4, 2031);
                        private final int miningLevel;
                        private final int durability;
                        DemoMaterials(int miningLevel, int durability) {
                            this.miningLevel = miningLevel;
                            this.durability = durability;
                        }
                        @Override public int getDurability() { return durability; }
                        @Override public float getMiningSpeedMultiplier() { return 6.0F; }
                        @Override public float getAttackDamage() { return 2.0F; }
                        @Override public int getMiningLevel() { return this.miningLevel; }
                        @Override public int getEnchantability() { return 10; }
                        @Override public Ingredient getRepairIngredient() { return Ingredient.EMPTY; }
                    }
                """.trimIndent(),
                "com/synth/demo/CustomTool.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.render.VertexConsumer;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.MiningToolItem;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public class CustomTool extends MiningToolItem {
                        public CustomTool() { super(1.0F, -2.0F, DemoMaterials.IRON, null, new Item.Settings().maxCount(1).maxDamageIfAbsent(250)); }
                        public boolean check(ItemStack stack, World world, BlockPos pos) {
                            if (!(stack.getItem() instanceof CustomTool tool)) return false;
                            return tool.isSuitableFor(stack, world.getBlockState(pos));
                        }
                        public void render(VertexConsumer vc) {
                            vc.vertex(0f, 0f, 0f).color(1f, 1f, 1f, 1f).light(0xF000F0).normal(0f, 1f, 0f).next();
                            vc.next();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(typedSdk).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected errors: ${r.refusals}")

        val matSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoMaterials.java"))
        assertTrue(matSrc.contains("getInverseTag()"), matSrc)
        assertTrue(matSrc.contains("INCORRECT_FOR_NETHERITE_TOOL"), matSrc)
        assertFalse(matSrc.contains("@Override\n    public int getMiningLevel()"), matSrc)

        val toolSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/CustomTool.java"))
        assertTrue(toolSrc.contains(".maxDamage(250)"), toolSrc)
        assertFalse(toolSrc.contains("maxDamageIfAbsent"), toolSrc)
        assertTrue(toolSrc.contains("stack.isSuitableFor(world.getBlockState(pos))"), toolSrc)
        assertFalse(toolSrc.contains(".next()"), toolSrc)

        // Negatives: level 5 ToolMaterial, pre-existing Settings maxDamageIfAbsent, prior maxDamage + maxDamageIfAbsent, side-effectful receiver isSuitableFor
        val negProj = tempDir.resolve("wave10a-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/BadTool.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.ToolMaterial;
                    import net.minecraft.recipe.Ingredient;
                    public class BadTool implements ToolMaterial {
                        @Override public int getDurability() { return 10; }
                        @Override public float getMiningSpeedMultiplier() { return 1f; }
                        @Override public float getAttackDamage() { return 1f; }
                        @Override public int getMiningLevel() { return 5; }
                        @Override public int getEnchantability() { return 1; }
                        @Override public Ingredient getRepairIngredient() { return Ingredient.EMPTY; }
                        public Item.Settings badSettings(Item.Settings s) { return s.maxDamageIfAbsent(50); }
                        public Item.Settings doubleDamage() { return new Item.Settings().maxDamage(10).maxDamageIfAbsent(50); }
                        private Item pickItem() { return null; }
                        public boolean badSuitable(ItemStack stack, BlockState state) { return pickItem().isSuitableFor(stack, state); }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.tool-material-api" }, "Expected ToolMaterial refusal: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.item-settings-max-damage" } == 2, "Expected 2 maxDamageIfAbsent refusals: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.item-is-suitable-for" }, "Expected side-effectful isSuitableFor refusal: ${rNeg.refusals}")
        assertTrue(negProj.resolve("java/com/synth/demo/BadTool.java").readText().contains("maxDamageIfAbsent"), "Refused file must remain untouched")
    }

    @Test
    fun `migrates EquipmentSlot static lookup, FoodComponent isSnack and Item isFood via generic Registry lambda inference, and TradeOfferList or TradeOffer APIs while refusing unprovable cases`() {
        val proj = tempDir.resolve("wave10b-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/TagReg.java" to """
                    package com.synth.demo;
                    import java.util.function.Predicate;
                    import net.minecraft.registry.Registry;
                    public class TagReg {
                        public static <T> void register(Registry<T> reg, Predicate<T> pred) {}
                    }
                """.trimIndent(),
                "com/synth/demo/AutoTags.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.EquipmentSlot;
                    import net.minecraft.entity.mob.MobEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.registry.Registries;
                    public class AutoTags {
                        public static void init() {
                            TagReg.register(Registries.ITEM, Item::isFood);
                            TagReg.register(Registries.ITEM, item -> item.isFood() && item.getFoodComponent().isSnack());
                            TagReg.register(Registries.ITEM, item -> MobEntity.getPreferredEquipmentSlot(item.getDefaultStack()) == EquipmentSlot.HEAD);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoVillagerMixin.java" to """
                    package com.synth.demo;
                    import java.util.ArrayList;
                    import java.util.List;
                    import net.minecraft.entity.passive.VillagerEntity;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.village.TradeOfferList;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(VillagerEntity.class)
                    public abstract class DemoVillagerMixin {
                        private List<TradeOfferList> offers = new ArrayList<>();
                        public void load(NbtCompound nbt) {
                            offers.add(new TradeOfferList(nbt.getCompound("old")));
                        }
                        public void save(NbtCompound nbt) {
                            nbt.put("old", this.offers.get(0).toNbt());
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoTrades.java" to """
                    package com.synth.demo;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.Items;
                    import net.minecraft.village.TradeOffer;
                    public class DemoTrades {
                        private static final class BuyHelper {
                            private final ItemStack buy;
                            public BuyHelper(ItemStack stack) { this.buy = stack; }
                            public TradeOffer build() {
                                return new TradeOffer(this.buy, new ItemStack(Items.EMERALD, 1), 10, 2, 0.05F);
                            }
                        }
                        public static TradeOffer direct() {
                            BuyHelper h = new BuyHelper(new ItemStack(Items.COAL, 15));
                            return new TradeOffer(new ItemStack(Items.EMERALD, 4), ItemStack.EMPTY, new ItemStack(Items.APPLE, 2), 8, 1, 0.05F);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(typedSdk).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected errors: ${r.refusals}")

        val tagSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/AutoTags.java"))
        assertTrue(tagSrc.contains("_mpItem -> _mpItem.getComponents().contains(DataComponentTypes.FOOD)"), tagSrc)
        assertTrue(tagSrc.contains("item.getComponents().contains(DataComponentTypes.FOOD)"), tagSrc)
        assertTrue(tagSrc.contains("item.getComponents().get(DataComponentTypes.FOOD).eatSeconds() <= 0.8F"), tagSrc)
        assertTrue(tagSrc.contains("net.minecraft.item.Equipment.fromStack(item.getDefaultStack())"), tagSrc)
        assertFalse(tagSrc.contains("MobEntity.getPreferredEquipmentSlot"), tagSrc)

        val mixSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoVillagerMixin.java"))
        assertTrue(mixSrc.contains("TradeOfferList.CODEC.parse("), mixSrc)
        assertTrue(mixSrc.contains("TradeOfferList.CODEC.encodeStart("), mixSrc)
        assertFalse(mixSrc.contains(".toNbt()"), mixSrc)

        val trSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/DemoTrades.java"))
        assertTrue(trSrc.contains("new net.minecraft.village.TradedItem(this.buy.getItem(), this.buy.getCount())"), trSrc)
        assertTrue(trSrc.contains("new net.minecraft.village.TradedItem(Items.EMERALD, 4)"), trSrc)
        assertTrue(trSrc.contains("java.util.Optional.empty()"), trSrc)

        // Negatives: TradeOfferList outside Entity + unproven TradeOffer buy ItemStack
        val negProj = tempDir.resolve("wave10b-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/BadTrades.java" to """
                    package com.synth.demo;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.village.TradeOffer;
                    import net.minecraft.village.TradeOfferList;
                    public class BadTrades {
                        public static TradeOfferList readStatic(NbtCompound nbt) { return new TradeOfferList(nbt); }
                        public static NbtCompound writeStatic(TradeOfferList list) { return list.toNbt(); }
                        public static TradeOffer unproven(ItemStack buy, ItemStack sell) {
                            return new TradeOffer(buy, sell, 5, 1, 0.05F);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.trade-offer-list-nbt" } == 2, "Expected 2 TradeOfferList refusals: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.trade-offer-ctor" }, "Expected TradeOffer refusal: ${rNeg.refusals}")
    }

    @Test
    fun `migrates Block onBreak override, HorizontalConnectingBlock getCodec, BakedQuadFactory 8-arg bake, PersistentState API, and EntityAttributeModifier record while refusing unsafe shapes`() {
        val proj = tempDir.resolve("wave10c-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/CustomFence.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.HorizontalConnectingBlock;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public class CustomFence extends HorizontalConnectingBlock {
                        public CustomFence(Settings settings) { super(2f, 2f, 16f, 16f, 24f, settings); }
                        @Override
                        public void onBreak(World world, BlockPos pos, BlockState state, PlayerEntity player) {
                            super.onBreak(world, pos, state, player);
                            if (pos.getY() < 0) return;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/QuadHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.model.BakedQuad;
                    import net.minecraft.client.render.model.BakedQuadFactory;
                    import net.minecraft.util.Identifier;
                    public class QuadHelper {
                        private final BakedQuadFactory factory = new BakedQuadFactory();
                        public BakedQuad make(Identifier id) {
                            return factory.bake(null, null, null, null, null, null, null, true, id);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/SavedState.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.attribute.EntityAttributeModifier;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.world.PersistentState;
                    import net.minecraft.world.PersistentStateManager;
                    public class SavedState extends PersistentState {
                        @Override
                        public NbtCompound writeNbt(NbtCompound nbt) { return nbt; }
                        public static SavedState fromNbt(NbtCompound nbt) { return new SavedState(); }
                        public static SavedState load(PersistentStateManager mgr) {
                            return mgr.getOrCreate(SavedState::fromNbt, SavedState::new, "demo_state");
                        }
                        public static double eval(EntityAttributeModifier mod) {
                            if (mod.getOperation() == EntityAttributeModifier.Operation.ADDITION) return mod.getValue();
                            if (mod.getOperation() == EntityAttributeModifier.Operation.MULTIPLY_BASE) return mod.getValue() * 2.0;
                            if (mod.getOperation() == EntityAttributeModifier.Operation.MULTIPLY_TOTAL) return mod.getValue() * 3.0;
                            return 0.0;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(typedSdk).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected errors: ${r.refusals}")

        val fenceSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/CustomFence.java"))
        assertTrue(fenceSrc.contains("getCodec()"), fenceSrc)
        assertTrue(fenceSrc.contains("public BlockState onBreak("), fenceSrc)
        assertTrue(fenceSrc.contains("BlockState _mpBreakState = super.onBreak(world, pos, state, player);"), fenceSrc)
        assertTrue(fenceSrc.contains("return _mpBreakState;"), fenceSrc)

        val quadSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/QuadHelper.java"))
        assertTrue(quadSrc.contains("factory.bake(null, null, null, null, null, null, null, true)"), quadSrc)

        val stateSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/SavedState.java"))
        assertTrue(stateSrc.contains("writeNbt(NbtCompound nbt, net.minecraft.registry.RegistryWrapper.WrapperLookup _mpRegistryLookup)"), stateSrc)
        assertTrue(stateSrc.contains("new net.minecraft.world.PersistentState.Type<>(SavedState::new, (_mpNbt, _mpLookup) -> SavedState.fromNbt(_mpNbt), null)"), stateSrc)
        assertTrue(stateSrc.contains("mod.operation()"), stateSrc)
        assertTrue(stateSrc.contains("mod.value()"), stateSrc)
        assertTrue(stateSrc.contains("Operation.ADD_VALUE"), stateSrc)
        assertTrue(stateSrc.contains("Operation.ADD_MULTIPLIED_BASE"), stateSrc)
        assertTrue(stateSrc.contains("Operation.ADD_MULTIPLIED_TOTAL"), stateSrc)

        // Negatives: side-effectful BakedQuadFactory id, PersistentStateManager.get, side-effectful getOrCreate, EntityAttributeModifier.getId / UUID ctor
        val negProj = tempDir.resolve("wave10c-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/BadState.java" to """
                    package com.synth.demo;
                    import java.util.UUID;
                    import java.util.function.Function;
                    import java.util.function.Supplier;
                    import net.minecraft.client.render.model.BakedQuad;
                    import net.minecraft.client.render.model.BakedQuadFactory;
                    import net.minecraft.entity.attribute.EntityAttributeModifier;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.world.PersistentState;
                    import net.minecraft.world.PersistentStateManager;
                    public class BadState extends PersistentState {
                        @Override public NbtCompound writeNbt(NbtCompound nbt) { return nbt; }
                        private Identifier computeId() { return null; }
                        public BakedQuad badQuad(BakedQuadFactory f) {
                            return f.bake(null, null, null, null, null, null, null, true, computeId());
                        }
                        private Function<NbtCompound, BadState> mkRead() { return null; }
                        private Supplier<BadState> mkSup() { return null; }
                        public BadState badGet(PersistentStateManager m) { return m.get(nbt -> new BadState(), "k"); }
                        public BadState badOrder(PersistentStateManager m) { return m.getOrCreate(mkRead(), mkSup(), "k"); }
                        public Object badMod(EntityAttributeModifier mod, UUID u) {
                            EntityAttributeModifier m2 = new EntityAttributeModifier(u, "hp", 2.0, EntityAttributeModifier.Operation.ADDITION);
                            return mod.getId();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.baked-quad-factory" }, "Expected BakedQuadFactory refusal: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.persistent-state-api" } == 2, "Expected 2 PersistentState refusals: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.attribute-modifier-record" } == 2, "Expected 2 EntityAttributeModifier refusals: ${rNeg.refusals}")
    }

    @Test
    fun `migrates src_main_generated datagen roots, fabric_mod_json placeholder ranges in gradle_properties, subproject JiJ remapping and mixins, plus BakedQuadFactory Mixin guard`() {
        val proj = tempDir.resolve("wave10d-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/UnusedQuadMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.model.BakedQuad;
                    import net.minecraft.client.render.model.BakedQuadFactory;
                    import net.minecraft.client.render.model.ModelBakeSettings;
                    import net.minecraft.client.render.model.json.ModelElementFace;
                    import net.minecraft.client.render.model.json.ModelRotation;
                    import net.minecraft.client.texture.Sprite;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.Direction;
                    import org.joml.Vector3f;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(BakedQuadFactory.class)
                    public class UnusedQuadMixin {
                        @Inject(method = "bake", at = @At("HEAD"))
                        private void onBake(Vector3f a, Vector3f b, ModelElementFace c, Sprite d, Direction e, ModelBakeSettings f, ModelRotation g, boolean h, Identifier modelId, CallbackInfoReturnable<BakedQuad> cir) {
                            if (h) return;
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("settings.gradle").writeText("rootProject.name = 'demo'\ninclude 'api'\n")
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id "fabric-loom" version "0.12-SNAPSHOT" apply false
            }
            allprojects {
                apply plugin: "fabric-loom"
                dependencies {
                    mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                }
            }
            sourceSets.main.java.srcDirs += ['java']
            sourceSets.main.resources.srcDirs += ['resources']
            dependencies {
                implementation include(project(path: ":api", configuration: "namedElements"))
            }
            """.trimIndent()
        )
        proj.resolve("gradle.properties").writeText("minecraft_version=1.20.1\nyarn_mappings=1.20.1+build.10\nmc_version_range=1.20.1\njava_version_range=>=17\n")
        proj.resolve("resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"minecraft":"${'$'}{mc_version_range}","java":"${'$'}{java_version_range}"}}"""
        )
        val genTag = proj.resolve("src/main/generated/data/demo/tags/blocks/mineable/paxel.json")
        Files.createDirectories(genTag.parent)
        genTag.writeText("""{"replace":false,"values":["minecraft:stone"]}""")
        val genRecipe = proj.resolve("src/main/generated/data/demo/recipes/paxel.json")
        Files.createDirectories(genRecipe.parent)
        genRecipe.writeText("""{"type":"minecraft:crafting_shaped","pattern":["A"],"key":{"A":{"item":"minecraft:stick"}},"result":{"item":"minecraft:stick"}}""")
        val apiBuild = proj.resolve("api/build.gradle")
        Files.createDirectories(apiBuild.parent)
        apiBuild.writeText("archivesBaseName = project.archives_base_name + '-api'\n")
        val apiFmj = proj.resolve("api/src/main/resources/fabric.mod.json")
        Files.createDirectories(apiFmj.parent)
        apiFmj.writeText("""{"schemaVersion":1,"id":"demo-api","version":"1.0.0","mixins":["demo-api.mixins.json"],"depends":{"minecraft":"1.20.1"}}""")
        val apiMix = proj.resolve("api/src/main/resources/demo-api.mixins.json")
        apiMix.writeText("""{"required":true,"package":"com.synth.demo.api.mixin","compatibilityLevel":"JAVA_17","mixins":[]}""")

        val ctx = Fabric1201SdkContext(null)
        val r1 = Fabric1201GradleBuildPass(ctx).apply(proj)
        val r2 = Fabric1201TypedApiPass(ctx).apply(proj)
        val r3 = Fabric1201ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, r1.errorCount + r2.errorCount + r3.errorCount, "Unexpected errors: ${r1.refusals + r2.refusals + r3.refusals}")

        val propsOut = proj.resolve("gradle.properties").readText()
        assertTrue(propsOut.contains("mc_version_range=~1.21.1"), propsOut)
        assertTrue(propsOut.contains("java_version_range=>=21"), propsOut)
        val rootBuildOut = proj.resolve("build.gradle").readText()
        assertTrue(rootBuildOut.contains("apply plugin: 'net.fabricmc.fabric-loom-remap'"), rootBuildOut)
        assertTrue(rootBuildOut.contains("implementation project(path: \":api\", configuration: \"namedElements\")"), rootBuildOut)
        assertTrue(rootBuildOut.contains("include project(\":api\")"), rootBuildOut)
        assertTrue(apiBuild.readText().contains("useLegacyMixinAp.set(true)"), apiBuild.readText())
        assertTrue(apiMix.readText().contains("\"JAVA_21\""), apiMix.readText())
        assertTrue(Files.isRegularFile(proj.resolve("src/main/generated/data/demo/tags/block/mineable/paxel.json")))
        val migratedGenRecipe = proj.resolve("src/main/generated/data/demo/recipe/paxel.json")
        assertTrue(Files.isRegularFile(migratedGenRecipe))
        assertTrue(migratedGenRecipe.readText().contains("\"id\": \"minecraft:stick\""))
        val unusedMixSrc = proj.resolve("java/com/synth/demo/UnusedQuadMixin.java").readText()
        assertFalse(unusedMixSrc.contains("Identifier modelId"), unusedMixSrc)

        // Negative: @Mixin(BakedQuadFactory) reading removed Identifier modelId must fail closed
        val negProj = tempDir.resolve("wave10d-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/ReadingQuadMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.model.BakedQuad;
                    import net.minecraft.client.render.model.BakedQuadFactory;
                    import net.minecraft.client.render.model.ModelBakeSettings;
                    import net.minecraft.client.render.model.json.ModelElementFace;
                    import net.minecraft.client.render.model.json.ModelRotation;
                    import net.minecraft.client.texture.Sprite;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.Direction;
                    import org.joml.Vector3f;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(BakedQuadFactory.class)
                    public class ReadingQuadMixin {
                        @Inject(method = "bake", at = @At("HEAD"))
                        private void onBake(Vector3f a, Vector3f b, ModelElementFace c, Sprite d, Direction e, ModelBakeSettings f, ModelRotation g, boolean h, Identifier modelId, CallbackInfoReturnable<BakedQuad> cir) {
                            if (modelId.getPath().equals("stone")) return;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.baked-quad-factory" }, "Expected BakedQuadFactory modelId read refusal: ${rNeg.refusals}")
    }

    @Test
    fun `retargets non-cancellable LivingEntity applyFoodEffects HEAD and TAIL Inject to 1_21_1 eatFood INVOKE while refusing cancellable or non-HEAD hooks`() {
        val proj = tempDir.resolve("wave10e-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/FoodMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(LivingEntity.class)
                    public abstract class FoodMixin {
                        @Inject(method = "applyFoodEffects", at = @At("HEAD"))
                        private void onEatHead(ItemStack stack, World world, LivingEntity target, CallbackInfo ci) {
                            if (!world.isClient && target.isAlive() && !stack.isEmpty()) return;
                        }
                        @Inject(method = "applyFoodEffects", at = @At("TAIL"))
                        private void onEatTail(ItemStack stack, World world, LivingEntity target, CallbackInfo ci) {
                            if (world.isClient) return;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(typedSdk).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected errors: ${r.refusals}")
        val out = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/FoodMixin.java"))
        assertTrue(out.contains("eatFood(Lnet/minecraft/world/World;Lnet/minecraft/item/ItemStack;Lnet/minecraft/component/type/FoodComponent;)Lnet/minecraft/item/ItemStack;"), out)
        assertTrue(out.contains("Lnet/minecraft/entity/LivingEntity;applyFoodEffects(Lnet/minecraft/component/type/FoodComponent;)V"), out)
        assertTrue(out.contains("At.Shift.AFTER"), out)
        assertTrue(out.contains("LivingEntity target = (net.minecraft.entity.LivingEntity) (Object) this;"), out)
        assertTrue(out.contains("CallbackInfoReturnable<net.minecraft.item.ItemStack> ci"), out)

        // Negatives: cancellable=true and non-HEAD/TAIL @At("RETURN") must fail closed
        val negProj = tempDir.resolve("wave10e-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/BadFoodMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(LivingEntity.class)
                    public abstract class BadFoodMixin {
                        @Inject(method = "applyFoodEffects", at = @At("HEAD"), cancellable = true)
                        private void badCancel(ItemStack stack, World world, LivingEntity target, CallbackInfo ci) {
                            ci.cancel();
                        }
                        @Inject(method = "applyFoodEffects", at = @At("RETURN"))
                        private void badAt(ItemStack stack, World world, LivingEntity target, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.living-entity-apply-food-effects" } == 2, "Expected 2 applyFoodEffects refusals: ${rNeg.refusals}")
    }

    @Test
    fun `migrates ExperienceDroppingBlock ctors, Item getMaxUseTime override, AreaEffectCloudEntity setColor, and Authlib 6 getTextures with strict refusals`() {
        val proj = tempDir.resolve("wave11a-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/OreBlocks.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Blocks;
                    import net.minecraft.block.ExperienceDroppingBlock;
                    import net.minecraft.util.math.intprovider.IntProvider;
                    import net.minecraft.util.math.intprovider.UniformIntProvider;
                    public class OreBlocks {
                        public static final Block ORE_A = new ExperienceDroppingBlock(
                            Block.Settings.copy(Blocks.STONE).strength(4f).requiresTool(),
                            UniformIntProvider.create(2, 5)
                        );
                        public static final Block ORE_B = new ExperienceDroppingBlock(Block.Settings.copy(Blocks.DEEPSLATE));
                        public static class CustomOre extends ExperienceDroppingBlock {
                            public CustomOre(Settings s, IntProvider xp) { super(s, xp); }
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DrinkAndCloud.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import com.mojang.authlib.minecraft.MinecraftProfileTexture;
                    import net.minecraft.entity.AreaEffectCloudEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.server.MinecraftServer;
                    public class DrinkAndCloud extends Item {
                        public DrinkAndCloud(Settings s) { super(s); }
                        @Override
                        public int getMaxUseTime(ItemStack stack) {
                            return super.getMaxUseTime(stack) + 8;
                        }
                        public static void tint(AreaEffectCloudEntity cloud) {
                            cloud.setColor(0x27ae60);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(typedSdk).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected errors: ${r.refusals}")

        val oreSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/OreBlocks.java"))
        assertTrue(oreSrc.contains("new ExperienceDroppingBlock(UniformIntProvider.create(2, 5), Block.Settings.copy(Blocks.STONE).strength(4f).requiresTool())"), oreSrc)
        assertTrue(oreSrc.contains("new ExperienceDroppingBlock(net.minecraft.util.math.intprovider.ConstantIntProvider.ZERO, Block.Settings.copy(Blocks.DEEPSLATE))"), oreSrc)
        assertTrue(oreSrc.contains("super(xp, s);"), oreSrc)

        val itemSrc = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/DrinkAndCloud.java"))
        assertTrue(itemSrc.contains("getMaxUseTime(ItemStack stack, LivingEntity _mpUser)"), itemSrc)
        assertTrue(itemSrc.contains("super.getMaxUseTime(stack, _mpUser)"), itemSrc)
        assertTrue(itemSrc.contains("cloud.setParticleType(net.minecraft.particle.EntityEffectParticleEffect.create(net.minecraft.particle.ParticleTypes.ENTITY_EFFECT, net.minecraft.util.math.ColorHelper.Argb.fullAlpha(0x27ae60)))"), itemSrc)

        // Negatives: side-effectful ExperienceDroppingBlock args, 1-arg getMaxUseTime call, cloud.getColor(), requireSecure=true & raw Map getTextures
        val negProj = tempDir.resolve("wave11a-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/BadWave11.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import com.mojang.authlib.minecraft.MinecraftProfileTexture;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.ExperienceDroppingBlock;
                    import net.minecraft.entity.AreaEffectCloudEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.util.math.intprovider.IntProvider;
                    public class BadWave11 {
                        private static AbstractBlock.Settings mkSettings() { return null; }
                        private static IntProvider mkXp() { return null; }
                        public static ExperienceDroppingBlock badOre() { return new ExperienceDroppingBlock(mkSettings(), mkXp()); }
                        public static ExperienceDroppingBlock sideEffect(AbstractBlock.Settings s) { return new ExperienceDroppingBlock(s, mkXp()); }
                        public static int badUse(Item item, ItemStack stack) { return item.getMaxUseTime(stack); }
                        public static int badColor(AreaEffectCloudEntity cloud) { return cloud.getColor(); }
                        public static Object badSecure(MinecraftServer server, GameProfile profile) {
                            return server.getSessionService().getTextures(profile, true).get(MinecraftProfileTexture.Type.SKIN);
                        }
                        public static Object badRawMap(MinecraftServer server, GameProfile profile) {
                            return server.getSessionService().getTextures(profile, false);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.experience-dropping-block" } == 2, "Expected ExperienceDroppingBlock refusal: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.item-max-use-time" }, "Expected getMaxUseTime call refusal: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.area-effect-cloud-color" }, "Expected getColor refusal: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.count { it.ruleId == "fabric.h1.authlib-session-textures" } == 2, "Expected 2 Authlib refusals: ${rNeg.refusals}")
    }

    @Test
    fun `migrates Gradle 9 jcenter removal in settings and build, top-level VERSION_21 sourceCompatibility, and Kotlin jvmTarget 17 to 21`() {
        val proj = tempDir.resolve("wave11b-gradle")
        writeSyntheticProject(
            proj,
            mapOf("com/synth/demo/Noop.java" to "package com.synth.demo; public class Noop {}"),
        )
        proj.resolve("settings.gradle").writeText(
            """
            pluginManagement {
                repositories {
                    jcenter()
                    gradlePluginPortal()
                }
            }
            """.trimIndent()
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.7-SNAPSHOT'
            }
            sourceCompatibility = JavaVersion.VERSION_21
            targetCompatibility = '17' // preserve comment
            java {
                sourceCompatibility = targetCompatibility = "1.8"
            }
            repositories {
                jcenter()
                mavenCentral()
            }
            dependencies {
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
            }
            tasks.withType(org.jetbrains.kotlin.gradle.tasks.KotlinCompile).all {
                kotlinOptions {
                    jvmTarget = "17"
                }
            }
            """.trimIndent()
        )
        val ctx = Fabric1201SdkContext()
        val r = Fabric1201GradleBuildPass(ctx).apply(proj)
        assertEquals(0, Fabric1201ResourceAndValidationPass(ctx).apply(proj).errorCount)
        assertEquals(0, r.errorCount, "Unexpected Gradle errors: ${r.refusals}")
        val settingsOut = proj.resolve("settings.gradle").readText()
        assertFalse(settingsOut.contains("jcenter()"), settingsOut)
        assertTrue(settingsOut.contains("mavenCentral()"), settingsOut)
        val buildOut = proj.resolve("build.gradle").readText()
        assertFalse(Regex("""(?m)^\s*jcenter\s*\(\s*\)\s*$""").containsMatchIn(buildOut), buildOut)
        assertTrue(buildOut.contains("java.sourceCompatibility = JavaVersion.VERSION_21"), buildOut)
        assertTrue(buildOut.contains("java.targetCompatibility = JavaVersion.VERSION_21"), buildOut)
        assertTrue(buildOut.contains("jvmTarget = \"21\""), buildOut)
        assertTrue(buildOut.contains("java.targetCompatibility = JavaVersion.VERSION_21 // preserve comment"), buildOut)
        assertTrue(buildOut.lines().any { it.trim() == "sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21" }, buildOut)
    }

    @Test
    fun `validates @Shadow fields against paired SDK, renames ThreadedAnvilChunkStorage, and migrates chained Gradle 9 sourceCompatibility and numeric yarn_mappings`() {
        val lockDir = tempDir.resolve("wave11c-shadow-field-sdk").also { Files.createDirectories(it) }
        fun sha256Hex(p: Path): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        fun makeUtilJar(jarPath: Path, withNextWorker: Boolean, countType: String): Path {
            val pool = javassist.ClassPool(true)
            val ct = pool.makeClass("net.minecraft.util.Util")
            ct.addField(javassist.CtField.make("private static final $countType WORKER_COUNT = 0;", ct))
            ct.addField(javassist.CtField.make("private static int STABLE_FLAG = 1;", ct))
            if (withNextWorker) {
                ct.addField(javassist.CtField.make("private static final java.util.concurrent.atomic.AtomicInteger NEXT_WORKER_ID = null;", ct))
            }
            val bytes = ct.toBytecode()
            ct.detach()
            java.util.jar.JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/util/Util.class"))
                jos.write(bytes)
                jos.closeEntry()
            }
            return jarPath
        }
        val srcJar = makeUtilJar(lockDir.resolve("source.jar"), withNextWorker = true, countType = "int")
        val tgtJar = makeUtilJar(lockDir.resolve("target.jar"), withNextWorker = false, countType = "long")
        val yarnJar = lockDir.resolve("yarn-1.21.1+build.3-v2.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(yarnJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/MANIFEST.MF"))
            jos.write("Manifest-Version: 1.0\n".toByteArray())
            jos.closeEntry()
        }
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.20.1-to-fabric-1.21.1",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": [{"path": "yarn-1.21.1+build.3-v2.jar", "sha256": "${sha256Hex(yarnJar)}"}]
            }
            """.trimIndent()
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val mCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val sdkPair = com.modporter.registry.SdkPair.resolve(lockFile, mCtx)!!

        // Positive: unchanged @Shadow field passes
        val okProj = tempDir.resolve("wave11c-ok")
        writeSyntheticProject(
            okProj,
            mapOf(
                "com/synth/demo/GoodUtilMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.Util;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Util.class)
                    public abstract class GoodUtilMixin {
                        @Shadow private static int STABLE_FLAG;
                    }
                """.trimIndent(),
            ),
        )
        val rOk = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(sdkPair)).apply(okProj)
        assertEquals(0, rOk.errorCount, "Unchanged @Shadow field should pass: ${rOk.refusals}")

        // Negative 1 & 2: removed @Shadow field + type-changed @Shadow field both fail closed
        val badProj = tempDir.resolve("wave11c-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadUtilMixin.java" to """
                    package com.synth.demo;
                    import java.util.concurrent.atomic.AtomicInteger;
                    import net.minecraft.util.Util;
                    import org.spongepowered.asm.mixin.Final;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Util.class)
                    public abstract class BadUtilMixin {
                        @Shadow @Final private static AtomicInteger NEXT_WORKER_ID;
                        @Shadow @Final private static int WORKER_COUNT;
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(sdkPair)).apply(badProj)
        assertEquals(
            2,
            rBad.refusals.count { it.ruleId == "fabric.h1.mixin-shadow-validation" },
            "Expected 2 @Shadow field refusals (removed + type-changed): ${rBad.refusals}"
        )

        // Positive: ThreadedAnvilChunkStorage rename + chained sourceCompatibility + numeric yarn_mappings
        val gradleProj = tempDir.resolve("wave11c-gradle")
        writeSyntheticProject(
            gradleProj,
            mapOf(
                "com/synth/demo/ChunkMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.world.ThreadedAnvilChunkStorage;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ThreadedAnvilChunkStorage.class)
                    public class ChunkMixin {}
                """.trimIndent(),
            ),
        )
        gradleProj.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.20.1
            yarn_mappings=10
            """.trimIndent()
        )
        gradleProj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.4-SNAPSHOT'
            }
            sourceSets.main.java.srcDirs += 'java'
            sourceSets.main.resources.srcDirs += 'resources'
            allprojects {
                sourceCompatibility = targetCompatibility = JavaVersion.VERSION_17
            }
            dependencies {
                mappings "net.fabricmc:yarn:${'$'}{project.minecraft_version}+build.${'$'}{project.yarn_mappings}:v2"
            }
            """.trimIndent()
        )
        val ctx = Fabric1201SdkContext(sdkPair)
        val rG = Fabric1201GradleBuildPass(ctx).apply(gradleProj)
        // The partial SDK above supplies only build and @Shadow evidence. Keep the
        // independent no-SDK type-table fixture separate from that class inventory.
        val types = Fabric1201SdkContext()
        val rT = Fabric1201TypedApiPass(types).apply(gradleProj)
        assertEquals(0, rG.errorCount, "Gradle errors: ${rG.refusals}")
        assertEquals(0, rT.errorCount, "Typed API errors: ${rT.refusals}")
        val gOut = ctx.staging(gradleProj).readText(gradleProj.resolve("build.gradle"))
        assertTrue(gOut.contains("project.java.sourceCompatibility = JavaVersion.VERSION_21; project.java.targetCompatibility = JavaVersion.VERSION_21"), gOut)
        val pOut = ctx.staging(gradleProj).readText(gradleProj.resolve("gradle.properties"))
        assertTrue(pOut.contains("yarn_mappings=3"), pOut)
        val cOut = types.staging(gradleProj).readText(gradleProj.resolve("java/com/synth/demo/ChunkMixin.java"))
        assertTrue(cOut.contains("import net.minecraft.server.world.ServerChunkLoadingManager;"), cOut)
        assertTrue(cOut.contains("@Mixin(ServerChunkLoadingManager.class)"), cOut)
    }

    @Test
    fun `migrates SandBlock to ColoredFallingBlock ColorCode, FluidDrainable tryDrainFluid overrides, and direct-owner @Shadow moves with strict refusals`() {
        val proj = tempDir.resolve("wave11d-pos")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/QuickBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.FluidDrainable;
                    import net.minecraft.block.SandBlock;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.WorldAccess;
                    public class QuickBlock extends SandBlock implements FluidDrainable {
                        public static final Block BASIC = new SandBlock(0xE0C880, AbstractBlock.Settings.create());
                        public QuickBlock(AbstractBlock.Settings s, int color) {
                            super(color, s);
                        }
                        @Override
                        public ItemStack tryDrainFluid(WorldAccess world, BlockPos pos, BlockState state) {
                            return ItemStack.EMPTY;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val typedSdk = Fabric1201SdkContext(null)
        val r = Fabric1201TypedApiPass(typedSdk).apply(proj)
        assertEquals(0, r.errorCount, "Unexpected errors: ${r.refusals}")
        val out = typedSdk.staging(proj).readText(proj.resolve("java/com/synth/demo/QuickBlock.java"))
        assertTrue(out.contains("import net.minecraft.block.ColoredFallingBlock;"), out)
        assertTrue(out.contains("extends ColoredFallingBlock"), out)
        assertTrue(out.contains("new ColoredFallingBlock(new net.minecraft.util.ColorCode(0xE0C880), AbstractBlock.Settings.create())"), out)
        assertTrue(out.contains("super(new net.minecraft.util.ColorCode(color), s);"), out)
        assertTrue(out.contains("tryDrainFluid(PlayerEntity _mpPlayer, WorldAccess world, BlockPos pos, BlockState state)"), out)

        // Negatives: non-int SandBlock color + 3-arg FluidDrainable.tryDrainFluid call must refuse
        val negProj = tempDir.resolve("wave11d-neg")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/BadQuick.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.FluidDrainable;
                    import net.minecraft.block.SandBlock;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.WorldAccess;
                    public class BadQuick {
                        public static SandBlock badSand(String badColor, AbstractBlock.Settings s) {
                            return new SandBlock(badColor, s);
                        }
                        public static ItemStack badDrain(FluidDrainable d, WorldAccess w, BlockPos p, BlockState s) {
                            return d.tryDrainFluid(w, p, s);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1201TypedApiPass(Fabric1201SdkContext(null)).apply(negProj)
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.sand-block-colored-falling" }, "Expected SandBlock refusal: ${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.ruleId == "fabric.h1.fluid-drainable" }, "Expected FluidDrainable call refusal: ${rNeg.refusals}")

        // Direct-owner @Shadow move (e.g., sendPacket moving from ServerPlayNetworkHandler to ServerCommonNetworkHandler)
        val lockDir = tempDir.resolve("wave11d-shadow-move").also { Files.createDirectories(it) }
        fun sha256Hex(p: Path): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        fun makeHierarchyJar(jarPath: Path, onChild: Boolean): Path {
            val pool = javassist.ClassPool(true)
            val parent = pool.makeClass("net.minecraft.server.network.ServerCommonNetworkHandler")
            val child = pool.makeClass("net.minecraft.server.network.ServerPlayNetworkHandler", parent)
            val owner = if (onChild) child else parent
            owner.addMethod(javassist.CtNewMethod.make("public void sendPacket(int id) {}", owner))
            owner.addField(javassist.CtField.make("private int serverFlag = 0;", owner))
            val pBytes = parent.toBytecode()
            val cBytes = child.toBytecode()
            child.detach()
            parent.detach()
            java.util.jar.JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/server/network/ServerCommonNetworkHandler.class"))
                jos.write(pBytes); jos.closeEntry()
                jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/server/network/ServerPlayNetworkHandler.class"))
                jos.write(cBytes); jos.closeEntry()
            }
            return jarPath
        }
        val srcJar = makeHierarchyJar(lockDir.resolve("source.jar"), onChild = true)
        val tgtJar = makeHierarchyJar(lockDir.resolve("target.jar"), onChild = false)
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.20.1-to-fabric-1.21.1",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val mCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val sdkPair = com.modporter.registry.SdkPair.resolve(lockFile, mCtx)!!
        val badMove = tempDir.resolve("wave11d-move-bad")
        writeSyntheticProject(
            badMove,
            mapOf(
                "com/synth/demo/NetMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(ServerPlayNetworkHandler.class)
                    public abstract class NetMixin {
                        @Shadow private int serverFlag;
                        @Shadow public abstract void sendPacket(int id);
                    }
                """.trimIndent(),
            ),
        )
        val rMove = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(sdkPair)).apply(badMove)
        assertEquals(
            2,
            rMove.refusals.count { it.ruleId == "fabric.h1.mixin-shadow-validation" },
            "Expected 2 refusals when @Shadow method/field moved from child to parent: ${rMove.refusals}"
        )
    }

    @Test
    fun `validates Mixin injector target descriptors and bare names against paired SDK while allowing unchanged, require=0, or remap=false hooks`() {
        val lockDir = tempDir.resolve("wave11e-inject-target").also { Files.createDirectories(it) }
        fun sha256Hex(p: Path): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        fun makePlayerJar(jarPath: Path, is1201: Boolean): Path {
            val pool = javassist.ClassPool(true)
            val ct = pool.makeClass("net.minecraft.server.network.ServerPlayerEntity")
            ct.addMethod(javassist.CtNewMethod.make("public void tick() {}", ct))
            val pos = pool.makeClass("net.minecraft.util.math.BlockPos")
            val direction = pool.makeClass("net.minecraft.util.math.Direction")
            val range = if (is1201) "isBedTooFarAway" else "isBedWithinRange"
            ct.addMethod(javassist.CtNewMethod.make("private boolean $range(${pos.name} p) { return true; }", ct))
            ct.addMethod(javassist.CtNewMethod.make("private boolean $range(${pos.name} p, ${direction.name} d) { return true; }", ct))
            if (is1201) {
                ct.addMethod(javassist.CtNewMethod.make("private boolean isBedTooFarAway(int x, int z) { return false; }", ct))
                ct.addMethod(javassist.CtNewMethod.make("public void legacyHook() {}", ct))
            } else {
                ct.addMethod(javassist.CtNewMethod.make("private boolean isBedWithinRange(int x, int z) { return true; }", ct))
            }
            val bytes = ct.toBytecode()
            ct.detach()
            java.util.jar.JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/server/network/ServerPlayerEntity.class"))
                jos.write(bytes); jos.closeEntry()
            }
            return jarPath
        }
        val srcJar = makePlayerJar(lockDir.resolve("source.jar"), is1201 = true)
        val tgtJar = makePlayerJar(lockDir.resolve("target.jar"), is1201 = false)
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.20.1-to-fabric-1.21.1",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val mCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val sdkPair = com.modporter.registry.SdkPair.resolve(lockFile, mCtx)!!

        // Positive: unchanged tick(), require=0 optional hook, and remap=false hook all pass
        val okProj = tempDir.resolve("wave11e-ok")
        writeSyntheticProject(
            okProj,
            mapOf(
                "com/synth/demo/GoodTargetMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(ServerPlayerEntity.class)
                    public class GoodTargetMixin {
                        @Inject(method = "tick", at = @At("HEAD"))
                        private void onTick(CallbackInfo ci) {}
                        @Inject(method = "legacyHook", at = @At("HEAD"), require = 0)
                        private void onOptional(CallbackInfo ci) {}
                        @Inject(method = "isBedTooFarAway(II)Z", at = @At("HEAD"), remap = false)
                        private void onNoRemap(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val rOk = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(sdkPair)).apply(okProj)
        assertEquals(0, rOk.errorCount, "Valid/optional @Inject hooks should pass: ${rOk.refusals}")

        val descriptor = "(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/util/math/Direction;)Z"
        val owner = "Lnet/minecraft/server/network/ServerPlayerEntity;"
        val fixture = okProj.resolve("java/com/synth/demo/GoodTargetMixin.java")
        val template = """
            package com.synth.demo;
            import net.minecraft.server.network.ServerPlayerEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            @Mixin(ServerPlayerEntity.class)
            public class GoodTargetMixin {
                @Inject(method = "isBedTooFarAway$descriptor", at = @At("HEAD"), cancellable = true)
                private void test(CallbackInfoReturnable<Boolean> cir) { cir.setReturnValue(true); }
                @Inject(method = {"${owner}isBedTooFarAway(Lnet/minecraft/util/math/BlockPos;)Z"}, at = @At("HEAD"))
                private void head() {}
                @other.Inject(method = "isBedTooFarAway$descriptor") private void unrelated() {}
                @Inject(method = "isBedTooFarAway$descriptor", at = @At("HEAD"), remap = false)
                private void unmapped() {}
            }
        """.trimIndent()
        fixture.writeText(template)
        fun migrate() = applyTypedAndValidate(okProj, Fabric1201SdkContext(sdkPair))
        val alias = migrate()
        assertEquals(0, alias.errorCount, alias.refusals.toString())
        val changed = fixture.readText()
        assertTrue(changed.contains("isBedWithinRange$descriptor") && changed.contains("cir.setReturnValue(true);"), changed)
        assertTrue(changed.contains("${owner}isBedWithinRange(Lnet/minecraft/util/math/BlockPos;)Z"), changed)
        assertEquals(2, changed.split("isBedTooFarAway$descriptor").size - 1, changed)
        assertTrue(migrate().changes.isEmpty(), "Renamed selectors must be stable")
        // This pair deliberately also declares an unreviewed (II)Z overload.
        // A same-name lookalike or a bare selector spanning unrelated overloads must not be rewritten.
        for (unknown in listOf("isBedTooFarAway(II)Z", "isBedTooFarAway")) {
            val input = template.replace("isBedTooFarAway$descriptor", unknown)
            fixture.writeText(input)
            assertTrue(migrate().refusals.any { it.ruleId == "fabric.h1.mixin-yarn-selector" })
            assertEquals(input, fixture.readText(), "Do not partially apply a rejected migration")
        }

        // Negative: removed explicit descriptor AND removed bare method name both fail closed
        val badProj = tempDir.resolve("wave11e-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadTargetMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(ServerPlayerEntity.class)
                    public class BadTargetMixin {
                        @Inject(method = "isBedTooFarAway(II)Z", at = @At("HEAD"))
                        private void onBed(CallbackInfo ci) {}
                        @Inject(method = "legacyHook", at = @At("HEAD"))
                        private void onLegacy(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1201ResourceAndValidationPass(Fabric1201SdkContext(sdkPair)).apply(badProj)
        assertEquals(
            2,
            rBad.refusals.count { it.ruleId == "fabric.h1.mixin-target-validation" },
            "Expected 2 @Inject target refusals: ${rBad.refusals}"
        )
    }

    @Test
    fun `requires paired Authlib signatures before translating texture lookups`() {
        val pkg = "com.mojang.authlib.minecraft"
        fun makeSdk(name: String, legacy: Boolean): String {
            val pool = javassist.ClassPool(true)
            val profile = pool.makeClass("com.mojang.authlib.GameProfile")
            val texture = pool.makeClass("$pkg.MinecraftProfileTexture")
            val record = pool.makeClass("$pkg.MinecraftProfileTextures")
            val service = pool.makeInterface("$pkg.MinecraftSessionService")
            if (legacy) {
                service.addMethod(javassist.CtNewMethod.abstractMethod(pool.get("java.util.Map"), "getTextures",
                    arrayOf(profile, javassist.CtClass.booleanType), null, service))
            } else {
                service.addMethod(javassist.CtNewMethod.abstractMethod(record, "getTextures", arrayOf(profile), null, service))
                record.addMethod(javassist.CtNewMethod.make("public $pkg.MinecraftProfileTexture skin() { return null; }", record))
            }
            val file = tempDir.resolve(name)
            java.util.jar.JarOutputStream(Files.newOutputStream(file)).use { out ->
                for (ct in listOf(profile, texture, record, service)) {
                    out.putNextEntry(java.util.jar.JarEntry(ct.name.replace('.', '/') + ".class"))
                    out.write(ct.toBytecode())
                    out.closeEntry()
                }
            }
            return java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))
                .joinToString("") { "%02x".format(it) }
        }
        val sourceHash = makeSdk("old.jar", true)
        val targetHash = makeSdk("new.jar", false)
        val lock = tempDir.resolve("sdk-lock.json")
        lock.writeText("""
            {"schema":"modporter.sdk-pair.v1","route":"fabric-1.20.1-to-fabric-1.21.1",
             "source":{"path":"old.jar","sha256":"$sourceHash"},"target":{"path":"new.jar","sha256":"$targetHash"},
             "sourceClasspath":[],"targetClasspath":[]}
        """.trimIndent())
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val context = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val pair = com.modporter.registry.SdkPair.resolve(lock, context)!!
        val project = tempDir.resolve("texture")
        val input = """
            package com.synth.demo;
            import com.mojang.authlib.GameProfile;
            import com.mojang.authlib.minecraft.MinecraftProfileTexture;
            import net.minecraft.server.MinecraftServer;
            class Texture {
                Object skin(MinecraftServer server, GameProfile profile) {
                    return server.getSessionService().getTextures(profile, false).get(MinecraftProfileTexture.Type.SKIN);
                }
            }
        """.trimIndent()
        writeSyntheticProject(project, mapOf("com/synth/demo/Texture.java" to input))
        val file = project.resolve("java/com/synth/demo/Texture.java")
        fun checkRefusal(sdk: Fabric1201SdkContext) {
            val before = file.readText()
            val result = Fabric1201TypedApiPass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == "fabric.h1.authlib-session-textures" })
            assertEquals(before, file.readText())
        }
        checkRefusal(Fabric1201SdkContext(null))
        file.writeText(input.replace("Type.SKIN", "Type.CAPE"))
        checkRefusal(Fabric1201SdkContext(pair))
        file.writeText(input.replace("profile, false", "profile, true"))
        checkRefusal(Fabric1201SdkContext(pair))
        file.writeText(input)
        val result = applyTypedAndValidate(project, Fabric1201SdkContext(pair))
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue(file.readText().contains("server.getSessionService().getTextures(profile).skin()"))
    }

    @Test
    fun `feature render ModifyArgs requires a unique SDK call site and unchanged argument slots`() {
        val base = "net.minecraft.client.render.entity.feature.FeatureRenderer"
        val owner = "net.minecraft.client.render.entity.feature.SampleFeatureRenderer"
        val model = "Lnet/minecraft/client/render/entity/model/EntityModel;"
        val matrices = "Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I"
        val prefix = "($model$model" + "Lnet/minecraft/util/Identifier;" + matrices + "Lnet/minecraft/entity/LivingEntity;FFFFFF"
        val old = prefix + "FFF)V"
        val new = prefix + "I)V"
        val caller = "($matrices" + "Lnet/minecraft/entity/passive/SheepEntity;FFFFFF)V"
        fun makeJar(name: String, desc: String, calls: Int): String {
            val pool = javassist.ClassPool(true)
            val parent = pool.makeClass(base)
            val child = pool.makeClass(owner, parent)
            fun render(ct: javassist.CtClass, signature: String, static: Boolean, body: javassist.bytecode.Bytecode.() -> Unit) {
                val cp = ct.classFile.constPool
                val method = javassist.bytecode.MethodInfo(cp, "render", signature)
                method.accessFlags = javassist.Modifier.PUBLIC or (if (static) javassist.Modifier.STATIC else 0)
                val code = javassist.bytecode.Bytecode(cp, 20, 20)
                code.body()
                code.addOpcode(javassist.bytecode.Opcode.RETURN)
                method.codeAttribute = code.toCodeAttribute()
                ct.classFile.addMethod(method)
            }
            render(parent, desc, true) {}
            render(child, caller, false) {
                repeat(calls) {
                    repeat(5) { addOpcode(javassist.bytecode.Opcode.ACONST_NULL) }
                    addIconst(0)
                    addOpcode(javassist.bytecode.Opcode.ACONST_NULL)
                    repeat(if (desc == old) 9 else 6) { addFconst(0f) }
                    if (desc == new) addIconst(0)
                    addInvokestatic(owner, "render", desc)
                }
            }
            val file = tempDir.resolve(name)
            java.util.jar.JarOutputStream(Files.newOutputStream(file)).use { out ->
                for (ct in listOf(parent, child)) {
                    out.putNextEntry(java.util.jar.JarEntry(ct.name.replace('.', '/') + ".class"))
                    out.write(ct.toBytecode())
                    out.closeEntry()
                }
            }
            return java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))
                .joinToString("") { "%02x".format(it) }
        }
        val source = makeJar("old.jar", old, 1)
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.20.1-to-fabric-1.21.1")!!
        val ctx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val proj = tempDir.resolve("render")
        val invoke = "L${owner.replace('.', '/')};render"
        val fixture = """
            package com.synth.demo;
            import $owner;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            import org.spongepowered.asm.mixin.injection.invoke.arg.Args;
            @Mixin(SampleFeatureRenderer.class)
            class Sample {
                @ModifyArgs(method = "render$caller", at = @At(value = "INVOKE", target = "$invoke$old"))
                private void modify(Args args) { args.set(2, args.get(6)); }
            }
        """.trimIndent()
        writeSyntheticProject(proj, mapOf("com/synth/demo/Sample.java" to fixture))
        val file = proj.resolve("java/com/synth/demo/Sample.java")
        for (calls in listOf(0, 2, 1)) {
            val target = makeJar("new.jar", new, calls)
            val lock = tempDir.resolve("sdk-lock.json")
            lock.writeText("""
                {"schema":"modporter.sdk-pair.v1","route":"fabric-1.20.1-to-fabric-1.21.1",
                 "source":{"path":"old.jar","sha256":"$source"},"target":{"path":"new.jar","sha256":"$target"},
                 "sourceClasspath":[],"targetClasspath":[]}
            """.trimIndent())
            val pair = com.modporter.registry.SdkPair.resolve(lock, ctx)!!
            fun migrate() = applyTypedAndValidate(proj, Fabric1201SdkContext(pair))
            fun reject(input: String) {
                file.writeText(input)
                val result = migrate()
                assertTrue(result.refusals.any { it.ruleId == "fabric.h1.feature-render-args" }, result.toString())
                assertEquals(input, file.readText())
            }
            if (calls != 1) {
                reject(fixture)
                continue
            }
            reject(fixture.replace("args.get(6)", "args.get(13)"))
            reject(fixture.replace("args.get(6)", "args.get(index)"))
            reject(fixture.replace("args.get(6)", "escape(args)"))
            file.writeText(fixture.replace("@ModifyArgs(", "@other.ModifyArgs("))
            assertTrue(migrate().changes.isEmpty())
            file.writeText(fixture)
            val result = migrate()
            assertEquals(0, result.errorCount, result.refusals.toString())
            assertTrue(file.readText().contains("$invoke$new"), file.readText())
            assertTrue(file.readText().contains("args.set(2, args.get(6))"))
            assertTrue(migrate().changes.isEmpty())
        }
    }
}

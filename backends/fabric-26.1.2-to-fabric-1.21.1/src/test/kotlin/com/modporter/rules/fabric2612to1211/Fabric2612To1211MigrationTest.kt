package com.modporter.rules.fabric2612to1211

import com.modporter.core.pipeline.PassSkipReason
import com.modporter.core.pipeline.Pipeline
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric2612To1211MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun fixtureSdk(
        table: Fabric2612To1211MappingTable? = null,
        stagedPipeline: Boolean = false,
        beforeCleanup: (Path) -> Unit = {},
        afterMove: (Int) -> Unit = {},
    ) = Fabric2612To1211SdkContext(
        sdkPair = null,
        mappingTableOverride = table,
        targetModsOverride = mapOf(
            "fabricloader" to Fabric2612To1211SdkContext.ModInfo("fabricloader", "0.18.4", tempDir.resolve("loader.jar")),
            "fabric-api" to Fabric2612To1211SdkContext.ModInfo("fabric-api", "0.116.7+1.21.1", tempDir.resolve("api.jar")),
        ),
        yarnFixture = "1.21.1+build.3",
        stagedPipeline = stagedPipeline,
        beforeCleanup = beforeCleanup,
        afterMove = afterMove,
    )

    private fun writeProject(root: Path, javaFiles: Map<String, String>) {
        Files.createDirectories(root.resolve("src/main/resources"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n" +
                "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n"
        )
        root.resolve("gradle.properties").writeText(
            "minecraft_version=26.1.2\nloader_version=0.19.5\nfabric_version=0.155.5+26.1.2\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom' version '1.17.21'
            }
            java.sourceCompatibility = JavaVersion.VERSION_25
            java.targetCompatibility = JavaVersion.VERSION_25
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                implementation "com.google.code.gson:gson:2.11.0"
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.release = 25
            }
            """.trimIndent() + "\n"
        )
        root.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":["demo.mixins.json"],"depends":{"fabricloader":">=0.19.5","minecraft":"~26.1.2","java":">=25"}}"""
        )
        root.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":true,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_25","mixins":["DemoMixin"],"client":[]}"""
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    @Test
    fun `backports unobfuscated 26_1_2 project to Yarn 1_21_1 cleanly`() {
        val proj = tempDir.resolve("native-2612")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import me.shedaniel.autoconfig.AutoConfigClient;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
                    import net.minecraft.client.gui.GuiGraphicsExtractor;
                    import net.minecraft.client.renderer.RenderPipelines;
                    import net.minecraft.core.component.DataComponents;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.component.TooltipDisplay;
                    import net.minecraft.world.level.gamerules.GameRules;
                    import org.joml.Matrix3x2fStack;
                    public class DemoMod implements CustomPacketPayload {
                        public static final Identifier ID = Identifier.fromNamespaceAndPath("demo", "ping");
                        public static final Identifier PARSED = Identifier.parse("demo:pong");
                        public static final CustomPacketPayload.Type<DemoMod> PAYLOAD_ID = new CustomPacketPayload.Type<>(ID);
                        @Override public CustomPacketPayload.Type<? extends CustomPacketPayload> type() { return PAYLOAD_ID; }
                        public String modId(EntrypointContainer<?> ep) { return ep.getProvider().getMetadata().getId(); }
                        public Object cfg() { return AutoConfigClient.getConfigScreen(Object.class, null); }
                        public void init() { PayloadTypeRegistry.clientboundPlay(); PayloadTypeRegistry.serverboundPlay(); }
                        public Object rule() { return GameRules.NATURAL_HEALTH_REGENERATION; }
                        public boolean hidden(ItemStack s) { return s.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT).hideTooltip(); }
                        public Component emptyText() { return Component.nullToEmpty("hi"); }
                        public void draw(GuiGraphicsExtractor g) {
                            Matrix3x2fStack m = g.pose();
                            m.pushMatrix();
                            m.translate(1, 2);
                            m.scale(2, 2);
                            g.text(null, "hi", 0, 0, 0xFFFFFF);
                            g.blit(RenderPipelines.GUI_TEXTURED, ID, 0, 0, 0.0f, 0.0f, 9, 9, 256, 256);
                            m.popMatrix();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/GuiHooksMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.client.gui.Gui;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Gui.class)
                    public class GuiHooksMixin {
                        @Inject(at = @At("HEAD"), method = "extractFood") void f(CallbackInfo ci) {}
                        @Inject(at = @At("RETURN"), method = "extractHearts") void h(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val ctx = fixtureSdk()
        val gRes = Fabric2612To1211GradleBuildPass(ctx).apply(proj)
        assertEquals(0, gRes.errorCount, "Unexpected gradle refusals: ${gRes.refusals}")
        val aRes = Fabric2612To1211ApiAndYarnPass(ctx).apply(proj)
        assertEquals(0, aRes.errorCount, "Unexpected api refusals: ${aRes.refusals}")
        val vRes = Fabric2612To1211ValidationPass(ctx).apply(proj)
        assertEquals(0, vRes.errorCount, "Unexpected validation refusals: ${vRes.refusals}")

        val mod = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        assertTrue(mod.contains("import net.minecraft.util.Identifier;"), mod)
        assertTrue(mod.contains("Identifier.of(\"demo\", \"ping\")"), mod)
        assertTrue(mod.contains("Identifier.of(\"demo:pong\")"), mod)
        assertTrue(mod.contains("CustomPayload.Id<DemoMod>"), mod)
        assertTrue(mod.contains("CustomPayload.Id<? extends CustomPayload> getId()"), mod)
        assertTrue(mod.contains("ep.getProvider().getMetadata().getId()"), mod)
        assertTrue(mod.contains("AutoConfig.getConfigScreen("), mod)
        assertTrue(mod.contains("PayloadTypeRegistry.playS2C()"), mod)
        assertTrue(mod.contains("PayloadTypeRegistry.playC2S()"), mod)
        assertTrue(mod.contains("GameRules.NATURAL_REGENERATION"), mod)
        assertTrue(mod.contains("s.contains(DataComponentTypes.HIDE_TOOLTIP)"), mod)
        assertTrue(mod.contains("Text.of(\"hi\")"), mod)
        assertTrue(mod.contains("DrawContext g"), mod)
        assertTrue(mod.contains("MatrixStack m = g.getMatrices();"), mod)
        assertTrue(mod.contains("m.push();"), mod)
        assertTrue(mod.contains("m.translate(1, 2, 0.0);"), mod)
        assertTrue(mod.contains("m.scale(2, 2, 1.0F);"), mod)
        assertTrue(mod.contains("m.pop();"), mod)
        assertTrue(mod.contains("g.drawTextWithShadow("), mod)
        assertTrue(mod.contains("g.drawTexture(ID, 0, 0, 0, 0.0f, 0.0f, 9, 9, 256, 256)"), mod)
        assertFalse(mod.contains("RenderPipelines"), mod)
        assertFalse(mod.contains("TooltipDisplay"), mod)

        val guiMixin = proj.resolve("src/main/java/com/synth/demo/mixin/GuiHooksMixin.java").readText()
        assertTrue(guiMixin.contains("method = \"renderFood\""), guiMixin)
        assertTrue(guiMixin.contains("method = \"renderHealthBar\""), guiMixin)

        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'net.fabricmc.fabric-loom-remap' version '1.18.2'"), build)
        assertTrue(build.contains("java.sourceCompatibility = JavaVersion.VERSION_21"), build)
        assertTrue(build.contains("mappings \"net.fabricmc:yarn:"), build)
        assertTrue(build.contains("modImplementation \"net.fabricmc:fabric-loader:"), build)
        assertTrue(build.contains("implementation \"com.google.code.gson:gson:2.11.0\""), build)
        assertFalse(build.contains("modImplementation \"com.google.code.gson:gson:2.11.0\""), build)
        assertTrue(proj.resolve("gradle.properties").readText().contains("yarn_mappings=1.21.1+build.3"))
        assertTrue(proj.resolve("gradle.properties").readText().contains("minecraft_version=1.21.1"))
        assertTrue(proj.resolve("src/main/resources/demo.mixins.json").readText().contains("\"JAVA_21\""))
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"~1.21.1\""), fmj)
        assertTrue(fmj.contains("\">=21\""), fmj)
    }

    @Test
    fun `preserves unrelated user methods maps stacks comments strings and shadowed types`() {
        val proj = tempDir.resolve("guard-project")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo/Guard.java" to """
                    package com.synth.demo;
                    import java.util.Map;
                    import java.util.Stack;
                    import net.minecraft.resources.Identifier;
                    public class Guard {
                        // GuiGraphicsExtractor.text("ignored")
                        static class Component {}
                        public static final Identifier ID = Identifier.fromNamespaceAndPath("demo", "ok");
                        public String level() { return "GuiGraphicsExtractor"; }
                        public Component localComp() { return new Component(); }
                        public String mapLookup(Map<String, String> m) { return m.getOrDefault("k", "Identifier.parse"); }
                        public void stackOps(Stack<String> st) { st.push("a"); st.pop(); }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = fixtureSdk()
        assertEquals(0, Fabric2612To1211ApiAndYarnPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612To1211ValidationPass(ctx).apply(proj).errorCount)
        val out = proj.resolve("src/main/java/com/synth/demo/Guard.java").readText()
        assertTrue(out.contains("// GuiGraphicsExtractor.text(\"ignored\")"), out)
        assertTrue(Regex("""static class Component\s*\{\s*\}""").containsMatchIn(out), out)
        assertTrue(out.contains("return new Component();"), out)
        assertTrue(Regex("""public String level\(\)\s*\{\s*return "GuiGraphicsExtractor";\s*\}""").containsMatchIn(out), out)
        assertTrue(out.contains("m.getOrDefault(\"k\", \"Identifier.parse\")"), out)
        assertTrue(out.contains("st.push(\"a\");"), out)
        assertTrue(out.contains("st.pop();"), out)
        assertTrue(out.contains("Identifier.of(\"demo\", \"ok\")"), out)
    }

    @Test
    fun `explicitly refuses 26_1_2-only and Java 25-only features without lossless 1_21_1 equivalents`() {
        val ctx = fixtureSdk()

        val consumableProj = tempDir.resolve("refuse-consumable")
        writeProject(
            consumableProj,
            mapOf(
                "com/synth/demo/BadConsumable.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.item.component.Consumable;
                    import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
                    public class BadConsumable {
                        public Consumable c;
                        public ApplyStatusEffectsConsumeEffect e;
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(consumableProj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" }
        )

        val pipelineProj = tempDir.resolve("refuse-pipeline")
        writeProject(
            pipelineProj,
            mapOf(
                "com/synth/demo/BadPipeline.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.renderer.RenderPipelines;
                    public class BadPipeline {
                        public Object p() { return RenderPipelines.GUI_OPAQUE; }
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(pipelineProj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" }
        )

        val tintedBlitProj = tempDir.resolve("refuse-tinted-blit")
        writeProject(
            tintedBlitProj,
            mapOf(
                "com/synth/demo/TintedBlit.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.GuiGraphicsExtractor;
                    import net.minecraft.client.renderer.RenderPipelines;
                    import net.minecraft.resources.Identifier;
                    public class TintedBlit {
                        public void draw(GuiGraphicsExtractor g, Identifier id) {
                            g.blit(RenderPipelines.GUI_TEXTURED, id, 0, 0, 0.0f, 0.0f, 9, 9, 256, 256, 0x80FF0000);
                        }
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(tintedBlitProj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" && it.reason.contains("tint") }
        )

        val tracingProj = tempDir.resolve("refuse-tracing")
        writeProject(
            tracingProj,
            mapOf(
                "com/synth/demo/BadTracing.java" to """
                    package com.synth.demo;
                    import net.minecraft.TracingExecutor;
                    public class BadTracing { public TracingExecutor exec; }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(tracingProj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" }
        )

        val java25Proj = tempDir.resolve("refuse-java25")
        writeProject(
            java25Proj,
            mapOf(
                "com/synth/demo/BadJava25.java" to """
                    package com.synth.demo;
                    import java.lang.ScopedValue;
                    public class BadJava25 { public ScopedValue<String> sv; }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(java25Proj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" }
        )

        val tooltipProj = tempDir.resolve("refuse-tooltip-display")
        writeProject(
            tooltipProj,
            mapOf(
                "com/synth/demo/BadTooltip.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.item.component.TooltipDisplay;
                    public class BadTooltip {
                        public Object d() { return TooltipDisplay.DEFAULT; }
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(tooltipProj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" }
        )

        val levelLoadProj = tempDir.resolve("refuse-levelload")
        writeProject(
            levelLoadProj,
            mapOf(
                "com/synth/demo/BadLevelLoad.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.level.progress.LevelLoadListener;
                    public class BadLevelLoad { public LevelLoadListener l; }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(levelLoadProj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" }
        )
    }

    @Test
    fun `backports pack_mcmeta to 1_21_1 formats and refuses overlays or bad json`() {
        val ctx = fixtureSdk()

        val both = tempDir.resolve("pack-both")
        writeProject(both, emptyMap())
        both.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"min_format":[84,0],"max_format":[101,1],"description":"Both"}}""")
        Files.createDirectories(both.resolve("src/main/resources/assets/demo"))
        Files.createDirectories(both.resolve("src/main/resources/data/demo"))
        assertEquals(0, Fabric2612To1211GradleBuildPass(ctx).apply(both).errorCount)
        val bText = both.resolve("src/main/resources/pack.mcmeta").readText().replace(Regex("\\s+"), "")
        assertFalse(bText.contains("min_format"), bText)
        assertFalse(bText.contains("max_format"), bText)
        assertTrue(bText.contains("\"pack_format\":48"), bText)
        assertTrue(bText.contains("\"min_inclusive\":34"), bText)
        assertTrue(bText.contains("\"max_inclusive\":48"), bText)

        val overlay = tempDir.resolve("pack-overlay")
        writeProject(overlay, emptyMap())
        overlay.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"min_format":[84,0],"max_format":[84,0],"description":"O"},"overlays":{"entries":[]}}""")
        assertTrue(Fabric2612To1211GradleBuildPass(ctx).apply(overlay).refusals.any { it.ruleId == "fabric.b2612.pack-mcmeta" })

        val badJson = tempDir.resolve("pack-bad")
        writeProject(badJson, emptyMap())
        badJson.resolve("src/main/resources/pack.mcmeta").writeText("{bad")
        assertTrue(Fabric2612To1211GradleBuildPass(ctx).apply(badJson).refusals.any { it.ruleId == "fabric.b2612.pack-mcmeta" })
    }

    @Test
    fun `validation pass refuses leftover 26_1_2-only imports and calls`() {
        val proj = tempDir.resolve("val-fail")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo/Leftover.java" to """
                    package com.synth.demo;
                    import net.minecraft.resources.Identifier;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    public class Leftover {
                        public Identifier id;
                        public void init() { PayloadTypeRegistry.clientboundPlay(); }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = fixtureSdk()
        val vRes = Fabric2612To1211ValidationPass(ctx).apply(proj)
        assertTrue(vRes.refusals.size >= 2, "Expected refusals for leftover Identifier and clientboundPlay: ${vRes.refusals}")
    }

    @Test
    fun `reverses proven Util TracingExecutor and unused IntegratedServer init mixins while refusing non-lossless uses`() {
        val ctx = fixtureSdk()

        // Positive case: reversible @Mixin(Util.class) and unused @Mixin(IntegratedServer.class) <init>
        val okProj = tempDir.resolve("reversible-mixins")
        writeProject(
            okProj,
            mapOf(
                "com/synth/demo/mixin/UtilMixin.java" to """
                    package com.synth.demo.mixin;
                    import java.util.concurrent.ExecutorService;
                    import net.minecraft.TracingExecutor;
                    import net.minecraft.util.Mth;
                    import net.minecraft.util.Util;
                    import org.spongepowered.asm.mixin.Final;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Mutable;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Util.class)
                    public abstract class UtilMixin {
                        @Shadow @Final @Mutable private static TracingExecutor BACKGROUND_EXECUTOR;
                        @Shadow @Final @Mutable private static TracingExecutor IO_POOL;
                        @Shadow private static void onThreadException(Thread t, Throwable ex) {}
                        @Inject(method = "backgroundExecutor", at = @At("HEAD"))
                        private static void onBg(CallbackInfoReturnable<TracingExecutor> ci) {
                            BACKGROUND_EXECUTOR = new TracingExecutor(makePool());
                        }
                        @Inject(method = "ioPool", at = @At("HEAD"))
                        private static void onIo(CallbackInfoReturnable<TracingExecutor> ci) {
                            IO_POOL = new TracingExecutor(makePool());
                        }
                        private static ExecutorService makePool() {
                            int x = Mth.clamp(2, 1, 4);
                            Runnable r = () -> onThreadException(null, null);
                            return null;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/IntegratedServerMixin.java" to """
                    package com.synth.demo.mixin;
                    import java.util.Optional;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.server.IntegratedServer;
                    import net.minecraft.server.Services;
                    import net.minecraft.server.WorldStem;
                    import net.minecraft.server.level.progress.LevelLoadListener;
                    import net.minecraft.server.packs.repository.PackRepository;
                    import net.minecraft.world.level.gamerules.GameRules;
                    import net.minecraft.world.level.storage.LevelStorageSource;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(IntegratedServer.class)
                    public class IntegratedServerMixin {
                        @Inject(method = "<init>", at = @At("RETURN"))
                        public void onInit(Thread t, Minecraft c, LevelStorageSource.LevelStorageAccess s, PackRepository p, WorldStem w, Optional<GameRules> gr, Services svc, LevelLoadListener ll, CallbackInfo ci) {
                            t.setPriority(5);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val aRes = Fabric2612To1211ApiAndYarnPass(ctx).apply(okProj)
        assertEquals(0, aRes.errorCount, "Expected clean backport for reversible mixins: ${aRes.refusals}")
        val vRes = Fabric2612To1211ValidationPass(ctx).apply(okProj)
        assertEquals(0, vRes.errorCount, "Expected clean validation for reversible mixins: ${vRes.refusals}")

        val utilOut = okProj.resolve("src/main/java/com/synth/demo/mixin/UtilMixin.java").readText()
        assertFalse(utilOut.contains("TracingExecutor"), utilOut)
        assertTrue(utilOut.contains("MAIN_WORKER_EXECUTOR = makePool();"), utilOut)
        assertTrue(utilOut.contains("IO_WORKER_EXECUTOR = makePool();"), utilOut)
        assertTrue(utilOut.contains("method = \"getMainWorkerExecutor\""), utilOut)
        assertTrue(utilOut.contains("method = \"getIoWorkerExecutor\""), utilOut)
        assertTrue(utilOut.contains("CallbackInfoReturnable<ExecutorService>"), utilOut)
        assertTrue(utilOut.contains("uncaughtExceptionHandler("), utilOut)
        assertTrue(utilOut.contains("MathHelper.clamp("), utilOut)

        val isOut = okProj.resolve("src/main/java/com/synth/demo/mixin/IntegratedServerMixin.java").readText()
        assertFalse(isOut.contains("LevelLoadListener"), isOut)
        assertFalse(isOut.contains("GameRules"), isOut)
        assertTrue(isOut.contains("WorldGenerationProgressListenerFactory ll"), isOut)
        assertTrue(isOut.contains("SaveLoader w, ApiServices svc"), isOut)

        // Negative case: IntegratedServer.<init> mixin actually uses LevelLoadListener in body -> MUST REFUSE
        val badIsProj = tempDir.resolve("bad-integrated-server")
        writeProject(
            badIsProj,
            mapOf(
                "com/synth/demo/mixin/BadIntegratedServerMixin.java" to """
                    package com.synth.demo.mixin;
                    import java.util.Optional;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.server.IntegratedServer;
                    import net.minecraft.server.Services;
                    import net.minecraft.server.WorldStem;
                    import net.minecraft.server.level.progress.LevelLoadListener;
                    import net.minecraft.server.packs.repository.PackRepository;
                    import net.minecraft.world.level.gamerules.GameRules;
                    import net.minecraft.world.level.storage.LevelStorageSource;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(IntegratedServer.class)
                    public class BadIntegratedServerMixin {
                        @Inject(method = "<init>", at = @At("RETURN"))
                        public void onInit(Thread t, Minecraft c, LevelStorageSource.LevelStorageAccess s, PackRepository p, WorldStem w, Optional<GameRules> gr, Services svc, LevelLoadListener ll, CallbackInfo ci) {
                            System.out.println(ll);
                        }
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric2612To1211ApiAndYarnPass(ctx).apply(badIsProj).refusals
                .any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" && it.reason.contains("NON_LOSSLESS_FEATURE") }
        )
    }

    @Test
    fun `handles split client sourcesets fabricApi module 6-arg text ARGB white and refuses custom-mapped 26_1_2`() {
        val ctx = fixtureSdk()

        val splitProj = tempDir.resolve("split-client")
        writeProject(splitProj, emptyMap())
        splitProj.resolve("gradle.properties").writeText(
            "minecraft_version=26.1.2\nloader_version=0.19.5\nloom_version=1.17.21\nfabric_api_version=0.155.5+26.1.2\n"
        )
        splitProj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom' version "${'$'}{loom_version}"
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation fabricApi.module("fabric-resource-loader-v0", project.fabric_api_version)
            }
            """.trimIndent() + "\n"
        )
        val clientJava = splitProj.resolve("src/client/java/com/synth/demo/ClientHud.java")
        Files.createDirectories(clientJava.parent)
        clientJava.writeText(
            """
            package com.synth.demo;
            import net.minecraft.client.gui.GuiGraphicsExtractor;
            import net.minecraft.client.renderer.RenderPipelines;
            import net.minecraft.resources.Identifier;
            import net.minecraft.util.ARGB;
            public class ClientHud {
                public void draw(GuiGraphicsExtractor g, Identifier id) {
                    g.text(null, "hi", 1, 2, 0xFFFFFF, false);
                    g.setTooltipForNextFrame(null, null, 3, 4);
                    g.blit(RenderPipelines.GUI_TEXTURED, id, 0, 0, 0.0f, 0.0f, 9, 9, 256, 256, ARGB.white(1.0F));
                    g.blit(RenderPipelines.GUI_TEXTURED, id, 1, 2, 0.0f, 0.0f, 9, 9, 256, 256, /* Opaque white tint */ 0xFFFFFFFF);
                }
            }
            """.trimIndent()
        )
        assertEquals(0, Fabric2612To1211GradleBuildPass(ctx).apply(splitProj).errorCount)
        assertEquals(0, Fabric2612To1211ApiAndYarnPass(ctx).apply(splitProj).errorCount)
        val build = splitProj.resolve("build.gradle").readText()
        assertTrue(build.contains("modImplementation fabricApi.module("), build)
        assertTrue(build.contains("useLegacyMixinAp.set(true)"), build)
        val hud = clientJava.readText()
        assertTrue(hud.contains("g.drawText(null, \"hi\", 1, 2, 0xFFFFFF, false);"), hud)
        assertTrue(hud.contains("g.drawTooltip(null, null, 3, 4);"), hud)
        assertTrue(hud.contains("g.drawTexture(id, 0, 0, 0, 0.0f, 0.0f, 9, 9, 256, 256);"), hud)
        assertTrue(hud.contains("g.drawTexture(id, 1, 2, 0, 0.0f, 0.0f, 9, 9, 256, 256);"), hud)

        // Custom-mapped 26.1.2 (e.g. modern-yarn) MUST be refused fail-closed
        val customMapProj = tempDir.resolve("custom-mapped-2612")
        writeProject(customMapProj, emptyMap())
        customMapProj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom-remap' version '1.15-SNAPSHOT'
            }
            dependencies {
                minecraft "com.mojang:minecraft:26.1.2"
                mappings "org.relativitymc:modern-yarn:26.1.2+build.1:v2"
            }
            """.trimIndent() + "\n"
        )
        val customRes = Fabric2612To1211GradleBuildPass(ctx).apply(customMapProj)
        assertTrue(customRes.refusals.any { it.reason.contains("UNSUPPORTED_LOADER_API") }, "${customRes.refusals}")

        // Kotlin mod source (.kt) MUST be refused fail-closed
        val ktProj = tempDir.resolve("kotlin-2612")
        writeProject(ktProj, emptyMap())
        val ktFile = ktProj.resolve("src/main/kotlin/com/synth/demo/DemoKtMod.kt")
        Files.createDirectories(ktFile.parent)
        ktFile.writeText("package com.synth.demo\nclass DemoKtMod\n")
        val ktRes = Fabric2612To1211ValidationPass(ctx).apply(ktProj)
        assertTrue(ktRes.refusals.any { it.reason.contains("UNSUPPORTED_LOADER_API") && it.reason.contains("Kotlin") }, "${ktRes.refusals}")
    }

    @Test
    fun `parses Tiny v2 leading-tab fields and methods and rewrites KeyMappingHelper and KeyMapping Category`() {
        // 1. Verify Tiny v2 leading-tab (\tf\t and \tm\t) parsing joins ProGuard + Intermediary + Yarn accurately
        val jarsDir = tempDir.resolve("sdk-test/jars")
        Files.createDirectories(jarsDir)
        val dummySrc = jarsDir.resolve("minecraft-26.1.2.jar")
        val dummyTgt = jarsDir.resolve("minecraft-1.21.1-yarn.jar")
        val interJar = jarsDir.resolve("intermediary-1.21.1-v2.jar")
        val yarnJar = jarsDir.resolve("yarn-1.21.1+build.3-v2.jar")
        val mojTxt = jarsDir.resolve("mojang-client-mappings-1.21.1.txt")
        fun writeZip(p: Path, entries: Map<String, String>) {
            java.util.zip.ZipOutputStream(Files.newOutputStream(p)).use { zos ->
                for ((k, v) in entries) {
                    zos.putNextEntry(java.util.zip.ZipEntry(k))
                    zos.write(v.toByteArray())
                    zos.closeEntry()
                }
            }
        }
        writeZip(dummySrc, emptyMap())
        writeZip(dummyTgt, emptyMap())
        writeZip(
            interJar,
            mapOf(
                "mappings/mappings.tiny" to (
                    "tiny\t2\t0\tofficial\tintermediary\n" +
                        "c\tfgm\tnet/minecraft/class_304\n" +
                        "\tf\tZ\tp\tfield_1653\n" +
                        "\tm\t()Z\tg\tmethod_1436\n"
                    )
            ),
        )
        writeZip(
            yarnJar,
            mapOf(
                "mappings/mappings.tiny" to (
                    "tiny\t2\t0\tintermediary\tnamed\n" +
                        "c\tnet/minecraft/class_304\tnet/minecraft/client/option/KeyBinding\n" +
                        "\tf\tZ\tfield_1653\tpressed\n" +
                        "\tm\t()Z\tmethod_1436\twasPressed\n"
                    )
            ),
        )
        mojTxt.writeText(
            "net.minecraft.client.KeyMapping -> fgm:\n" +
                "    boolean isDown -> p\n" +
                "    113:117:boolean consumeClick() -> g\n"
        )
        val table = Fabric2612To1211MappingTable.load(dummySrc, dummyTgt, emptyList(), listOf(interJar, yarnJar))
        assertEquals("net.minecraft.client.option.KeyBinding", table.mojToYarnClass["net.minecraft.client.KeyMapping"])
        assertEquals(
            Fabric2612To1211MappingTable.MemberLookup.Renamed("wasPressed"),
            table.lookupMethod("net.minecraft.client.KeyMapping", "consumeClick", 0),
        )
        assertEquals(
            Fabric2612To1211MappingTable.MemberLookup.Renamed("pressed"),
            table.lookupField("net.minecraft.client.KeyMapping", "isDown"),
        )
        assertEquals("wasPressed", table.lookupExactMethod("net.minecraft.client.KeyMapping", "consumeClick", "()Z"))
        assertEquals("wasPressed", table.lookupBareUniqueMethod("net.minecraft.client.KeyMapping", "consumeClick"))

        // 2. Verify KeyMappingHelper + KeyMapping.Category backport
        val kbProj = tempDir.resolve("keybinds-2612")
        writeProject(
            kbProj,
            mapOf(
                "com/synth/demo/MyKeys.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
                    import net.minecraft.client.KeyMapping;
                    import net.minecraft.resources.Identifier;
                    public class MyKeys {
                        public static KeyMapping openKey;
                        public static void init() {
                            KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("demo", "main"));
                            openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.demo.open", 79, cat));
                            while (openKey.consumeClick()) {}
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612To1211SdkContext(null, table)
        val apiRes = Fabric2612To1211ApiAndYarnPass(sdkCtx).apply(kbProj)
        assertEquals(0, apiRes.errorCount, "Unexpected refusals: ${apiRes.refusals}")
        val out = kbProj.resolve("src/main/java/com/synth/demo/MyKeys.java").readText()
        assertTrue(out.contains("import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;"), out)
        assertTrue(out.contains("String cat = \"key.category.demo.main\";"), out)
        assertTrue(out.contains("KeyBindingHelper.registerKeyBinding(new KeyBinding("), out)
        assertTrue(out.contains("while (openKey.wasPressed())"), out)

        // 3. Verify compound minecraft range + java_version in gradle.properties + MutableComponent.withStyle disambiguation
        val rangeProj = tempDir.resolve("range-2612")
        writeProject(
            rangeProj,
            mapOf(
                "com/synth/demo/StyleDemo.java" to """
                    package com.synth.demo;
                    import net.minecraft.ChatFormatting;
                    import net.minecraft.network.chat.MutableComponent;
                    import net.minecraft.network.chat.Style;
                    public class StyleDemo {
                        public void f(MutableComponent c, Style s, ChatFormatting fmt) {
                            c.withStyle(st -> st);
                            c.withStyle(fmt);
                            c.withStyle(s);
                        }
                    }
                """.trimIndent(),
            ),
        )
        rangeProj.resolve("gradle.properties").writeText("minecraft_version=26.1.2\nloader_version=0.19.5\nfabric_version=0.155.5+26.1.2\njava_version=25\n")
        rangeProj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"rangedemo","version":"1.0.0","depends":{"fabricloader":">=0.19.5","minecraft":">=26.1.2 <=26.3","java":">=25"}}"""
        )
        val bounded = rangeProj.resolve("src/main/resources/fabric.mod.json")
        val original = bounded.readText()
        assertTrue(Fabric2612To1211GradleBuildPass(fixtureSdk()).apply(rangeProj).errorCount > 0)
        assertEquals(original, bounded.readText())
        bounded.writeText(original.replace(">=26.1.2 <=26.3", "~26.1.2"))
        assertEquals(0, Fabric2612To1211GradleBuildPass(fixtureSdk()).apply(rangeProj).errorCount)
        assertEquals(0, Fabric2612To1211ApiAndYarnPass(fixtureSdk()).apply(rangeProj).errorCount)
        assertTrue(rangeProj.resolve("gradle.properties").readText().contains("java_version=21"))
        assertTrue(rangeProj.resolve("src/main/resources/fabric.mod.json").readText().contains("\"~1.21.1\""))
        val styled = rangeProj.resolve("src/main/java/com/synth/demo/StyleDemo.java").readText()
        assertTrue(styled.contains("c.styled(st -> st);"), styled)
        assertTrue(styled.contains("c.formatted(fmt);"), styled)
        assertTrue(styled.contains("c.setStyle(s);"), styled)
    }

    @Test
    fun `remaps classtweaker datapack attributes settings loom pattern matching screen and command APIs with strict refusals`() {
        val syntheticTable = Fabric2612To1211MappingTable(
            mojToYarnClass = mapOf(
                "net.minecraft.server.packs.repository.PackRepository" to "net.minecraft.resource.ResourcePackManager",
                "net.minecraft.world.entity.animal.Animal" to "net.minecraft.entity.passive.AnimalEntity",
                "net.minecraft.client.gui.screens.Screen" to "net.minecraft.client.gui.screen.Screen",
                "net.minecraft.world.level.Level" to "net.minecraft.world.World",
            ),
            ambiguousClasses = emptySet(),
            mojToYarnField = mapOf(
                ("net.minecraft.server.packs.repository.PackRepository" to "available") to "profiles",
                ("net.minecraft.client.gui.screens.Screen" to "minecraft") to "client",
                ("net.minecraft.client.gui.screens.Screen" to "font") to "textRenderer",
            ),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            mojToYarnMethod = mapOf(
                Triple("net.minecraft.server.packs.repository.PackRepository", "discoverAvailable", 0) to "providePackProfiles",
                Triple("net.minecraft.server.packs.repository.PackRepository", "getSelectedPacks", 0) to "getEnabledProfiles",
                Triple("net.minecraft.server.MinecraftServer", "getPackRepository", 0) to "getDataPackManager",
                Triple("net.minecraft.world.entity.animal.Animal", "mobInteract", 2) to "interactMob",
                Triple("net.minecraft.world.level.Level", "isClientSide", 0) to "isClient",
                Triple("net.minecraft.client.gui.screens.Screen", "addRenderableWidget", 1) to "addDrawableChild",
                Triple("net.minecraft.client.gui.screens.Screen", "onClose", 0) to "close",
                Triple("net.minecraft.commands.CommandSourceStack", "sendSuccess", 2) to "sendFeedback",
            ),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            mojMethodExactDesc = mapOf(
                Triple("net.minecraft.server.packs.repository.PackRepository", "discoverAvailable", "()Ljava/util/Map;") to "providePackProfiles",
            ),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = setOf("net.minecraft.resource.ResourcePackManager"),
            targetMembers = setOf(
                Triple("net/minecraft/resource/ResourcePackManager", "providePackProfiles", "()Ljava/util/Map;"),
                Triple("net/minecraft/resource/ResourcePackManager", "profiles", "Ljava/util/Map;"),
            ),
        )
        val sdkCtx = fixtureSdk(syntheticTable)

        val proj = tempDir.resolve("rich-2612-backport")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo/RichDemo.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.context.CommandContext;
                    import java.net.URI;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
                    import net.fabricmc.fabric.api.event.player.UseEntityCallback;
                    import net.minecraft.SharedConstants;
                    import net.minecraft.client.gui.GuiGraphicsExtractor;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.commands.CommandSourceStack;
                    import net.minecraft.commands.Commands;
                    import net.minecraft.network.chat.ClickEvent;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.network.chat.HoverEvent;
                    import net.minecraft.world.entity.animal.Animal;
                    public class RichDemo extends Screen {
                        public RichDemo() { super(Component.literal("hi")); }
                        public void initHook(CommandContext<CommandSourceStack> ctx) throws Exception {
                            UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
                                if (world.isClientSide() || !(entity instanceof Animal target)) return null;
                                return target.mobInteract(player, hand);
                            });
                            ServerTickEvents.END_LEVEL_TICK.register(lvl -> {});
                            Object req = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS);
                            ctx.getSource().sendSuccess(() -> Component.literal(SharedConstants.getCurrentVersion().name()), false);
                            var srv = ctx.getSource().getServer();
                            var repo = srv.getPackRepository();
                            repo.getSelectedPacks();
                            Object h = new HoverEvent.ShowText(Component.literal("tip"));
                            Object c = new ClickEvent.OpenUrl(new URI("https://example.com"));
                            addRenderableWidget(null);
                            onClose();
                            if (minecraft != null) { minecraft.toString(); }
                        }
                        @Override
                        public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float dt) {
                            super.extractRenderState(g, mx, my, dt);
                            g.centeredText(this.font, this.title, 10, 20, 0xFFFFFFFF);
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom'
            }
            dependencies {
                minecraft "com.mojang:minecraft:26.1.2"
                implementation "net.fabricmc:fabric-loader:0.19.5"
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("settings.gradle").writeText(
            """
            pluginManagement {
                resolutionStrategy {
                    eachPlugin {
                        if (requested.id.id == 'net.fabricmc.fabric-loom') {
                            useModule("net.fabricmc:fabric-loom:${'$'}{loom_version}")
                        }
                    }
                }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/resources/demo.classtweaker").writeText(
            "classTweaker\tv1\tofficial\n" +
                "accessible\tmethod\tnet/minecraft/server/packs/repository/PackRepository\tdiscoverAvailable\t()Ljava/util/Map;\n" +
                "mutable\tfield\tnet/minecraft/server/packs/repository/PackRepository\tavailable\tLjava/util/Map;\n"
        )
        val enchJson = proj.resolve("src/main/resources/data/demo/enchantment/step.json")
        Files.createDirectories(enchJson.parent)
        enchJson.writeText(
            """{"effects":{"minecraft:attributes":[{"attribute":"minecraft:step_height","operation":"add_value"},{"attribute":"minecraft:block_interaction_range","operation":"add_value"}]}}"""
        )

        val gRes = Fabric2612To1211GradleBuildPass(sdkCtx).apply(proj)
        assertEquals(0, gRes.errorCount, "Unexpected gradle refusals: ${gRes.refusals}")
        val aRes = Fabric2612To1211ApiAndYarnPass(sdkCtx).apply(proj)
        assertEquals(0, aRes.errorCount, "Unexpected API refusals: ${aRes.refusals}")

        // Verify Gradle + settings.gradle + classtweaker + datapack attribute backports
        assertTrue(proj.resolve("build.gradle").readText().contains("id 'net.fabricmc.fabric-loom-remap'"))
        val settingsOut = proj.resolve("settings.gradle").readText()
        assertTrue(settingsOut.contains("'net.fabricmc.fabric-loom-remap'"), settingsOut)
        assertTrue(settingsOut.contains("net.fabricmc:fabric-loom:"), settingsOut)
        val ctOut = proj.resolve("src/main/resources/demo.classtweaker").readText()
        assertTrue(ctOut.contains("classTweaker\tv1\tnamed"), ctOut)
        assertTrue(ctOut.contains("accessible\tmethod\tnet/minecraft/resource/ResourcePackManager\tprovidePackProfiles\t()Ljava/util/Map;"), ctOut)
        assertTrue(ctOut.contains("mutable\tfield\tnet/minecraft/resource/ResourcePackManager\tprofiles\tLjava/util/Map;"), ctOut)
        val enchOut = enchJson.readText()
        assertTrue(enchOut.contains("\"minecraft:generic.step_height\""), enchOut)
        assertTrue(enchOut.contains("\"minecraft:player.block_interaction_range\""), enchOut)

        // Verify Java AST rewrites
        val javaOut = proj.resolve("src/main/java/com/synth/demo/RichDemo.java").readText()
        assertTrue(javaOut.contains("world.isClient()"), javaOut)
        assertTrue(javaOut.contains("entity instanceof AnimalEntity target"), javaOut)
        assertTrue(javaOut.contains("target.interactMob(player, hand)"), javaOut)
        assertTrue(javaOut.contains("ServerTickEvents.END_WORLD_TICK"), javaOut)
        assertTrue(javaOut.contains("source -> source.hasPermissionLevel(2)"), javaOut)
        assertTrue(javaOut.contains("ctx.getSource().sendFeedback("), javaOut)
        assertTrue(javaOut.contains("srv.getDataPackManager()"), javaOut)
        assertTrue(javaOut.contains("repo.getEnabledProfiles()"), javaOut)
        assertTrue(javaOut.contains("getName()"), javaOut)
        assertTrue(javaOut.contains("new HoverEvent(HoverEvent.Action.SHOW_TEXT"), javaOut)
        assertTrue(javaOut.contains("new ClickEvent(ClickEvent.Action.OPEN_URL, (new URI(\"https://example.com\")).toString())"), javaOut)
        assertTrue(javaOut.contains("addDrawableChild(null);"), javaOut)
        assertTrue(javaOut.contains("close();"), javaOut)
        assertTrue(javaOut.contains("if (client != null)"), javaOut)
        assertTrue(javaOut.contains("public void render(DrawContext g, int mx, int my, float dt)"), javaOut)
        assertTrue(javaOut.contains("super.render(g, mx, my, dt);"), javaOut)
        assertTrue(javaOut.contains("g.drawCenteredTextWithShadow(this.textRenderer, this.title, 10, 20, 0xFFFFFFFF);"), javaOut)

        // Negative refusal tests: 26.1-only attribute, unsupported classtweaker directive, non-constant Commands.hasPermission
        val badProj = tempDir.resolve("bad-2612-backport")
        writeProject(
            badProj,
            mapOf(
                "com/synth/demo/BadPerm.java" to """
                    package com.synth.demo;
                    import net.minecraft.commands.Commands;
                    public class BadPerm {
                        public Object f(Object custom) { return Commands.hasPermission(custom); }
                    }
                """.trimIndent(),
            ),
        )
        badProj.resolve("src/main/resources/bad.classtweaker").writeText(
            "classTweaker\tv1\tofficial\ninject-interface\tnet/minecraft/Foo\tcom/demo/Bar\n"
        )
        val badEnch = badProj.resolve("src/main/resources/data/demo/enchantment/cam.json")
        Files.createDirectories(badEnch.parent)
        badEnch.writeText("""{"effects":{"minecraft:attributes":[{"attribute":"minecraft:camera_distance"}]}}""")

        val badG = Fabric2612To1211GradleBuildPass(sdkCtx).apply(badProj)
        assertTrue(badG.refusals.any { it.ruleId == "fabric.b2612.access-widener-remap" && it.reason.contains("NON_LOSSLESS_FEATURE") }, "${badG.refusals}")
        assertTrue(badG.refusals.any { it.ruleId == "fabric.b2612.datapack-attribute-ids" && it.reason.contains("camera_distance") }, "${badG.refusals}")
        val badA = Fabric2612To1211ApiAndYarnPass(sdkCtx).apply(badProj)
        assertTrue(badA.refusals.any { it.ruleId == "fabric.b2612.refuse-unsupported-2612-feature" && it.reason.contains("hasPermission") }, "${badA.refusals}")

        // Negative refusal test: mixins declared without archives_base_name or fabric.mod.json id -> MUST NOT guess "mod-refmap.json"
        val noIdMixinProj = tempDir.resolve("no-id-mixin-2612")
        writeProject(noIdMixinProj, emptyMap())
        noIdMixinProj.resolve("gradle.properties").writeText("minecraft_version=26.1.2\nloader_version=0.19.5\nfabric_version=0.155.5+26.1.2\n")
        noIdMixinProj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"version":"1.0.0","mixins":["demo.mixins.json"],"depends":{"fabricloader":">=0.19.5","minecraft":"~26.1.2","java":">=25"}}"""
        )
        val noIdRes = Fabric2612To1211GradleBuildPass(fixtureSdk()).apply(noIdMixinProj)
        assertTrue(
            noIdRes.refusals.any { it.ruleId == "fabric.b2612.mixin-legacy-ap" && it.reason.contains("NON_LOSSLESS_FEATURE") },
            "Expected fail-closed refusal when archiveBase/modId missing for mixin refmap: ${noIdRes.refusals}",
        )
        assertFalse(noIdMixinProj.resolve("build.gradle").readText().contains("mod-refmap.json"))
    }

    @Test
    fun `late datapack errors discard build resource and access widener edits before Java`() {
        for ((index, invalid) in listOf("{", """{"attribute":"minecraft:camera_distance"}""").withIndex()) {
            val root = tempDir.resolve("atomic-$index")
            writeProject(root, mapOf("Demo.java" to "import net.minecraft.resources.Identifier; class Demo { Identifier key; }"))
            val res = root.resolve("src/main/resources")
            val data = Files.createDirectories(res.resolve("data/demo/enchantment"))
            data.resolve("a.json").writeText("""{"attribute":"minecraft:step_height"}""")
            data.resolve("z.json").writeText(invalid)
            res.resolve("demo.classtweaker").writeText("classTweaker\tv1\tofficial\n")
            fun snapshot() = Files.walk(root).use { files ->
                files.filter { Files.isRegularFile(it) }.toList().associateWith { it.readText() }
            }
            val before = snapshot()
            val sdk = fixtureSdk()
            val passes = listOf(
                Fabric2612To1211GradleBuildPass(sdk), Fabric2612To1211ApiAndYarnPass(sdk), Fabric2612To1211ValidationPass(sdk),
            )
            for (dryRun in listOf(true, false)) {
                val result = Pipeline(passes, dryRun = dryRun).run(root)
                val build = result.passResults.single()
                assertTrue(build.refusals.any { it.ruleId == "fabric.b2612.datapack-attribute-ids" })
                assertTrue(build.acceptedMatches.isEmpty())
                assertEquals(0, result.totalChanges)
                assertEquals(listOf(PassSkipReason.EARLIER_FAILURE, PassSkipReason.EARLIER_FAILURE),
                    result.unrunPasses.map { it.reason })
                assertEquals(before, snapshot())
            }
        }
    }

    private fun snapshot(): Map<String, String> = Files.walk(tempDir).use { paths ->
        paths.toList().associate { path ->
            tempDir.relativize(path).toString() to when {
                Files.isSymbolicLink(path) -> "link:" + Files.readSymbolicLink(path)
                Files.isDirectory(path) -> "directory"
                else -> java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
            }
        }
    }

    private fun passes(sdk: Fabric2612To1211SdkContext = fixtureSdk(stagedPipeline = true)) = listOf(
        Fabric2612To1211GradleBuildPass(sdk), Fabric2612To1211ApiAndYarnPass(sdk), Fabric2612To1211ValidationPass(sdk),
    )

    private fun assertRefused(root: Path, expected: String = "", sdk: Fabric2612To1211SdkContext = fixtureSdk(stagedPipeline = true)) {
        val sentinel = tempDir.resolve("outside.json")
        if (!Files.exists(sentinel)) sentinel.writeText("""{"compatibilityLevel":"JAVA_25"}""")
        val before = snapshot()
        for (preview in listOf(true, false)) {
            val result = Pipeline(passes(sdk), dryRun = preview).run(root)
            assertEquals(before, snapshot(), "preview=$preview")
            assertTrue(result.totalErrors > 0 && result.totalChanges == 0, result.summary())
            assertTrue(result.passResults.all { it.acceptedMatches.isEmpty() })
            if (expected.isNotEmpty()) assertTrue(result.passResults.flatMap { it.refusals }.any {
                expected in it.ruleId || expected in it.reason
            }, result.passResults.toString())
        }
    }

    private val good = "import net.minecraft.resources.Identifier; class Good { Identifier id; }"

    @Test
    fun `owned paths reject external metadata source roots and links before preview or apply`() {
        val external = tempDir.resolve("outside.json")
        external.writeText("""{"compatibilityLevel":"JAVA_25"}""")
        val unsafe = listOf(external.toString(), "../../../../outside.json", "C:outside.json", "C:/outside.json",
            """\\host\share\outside.json""", """/rooted.json""", """..\outside.json""")
        for ((index, path) in unsafe.withIndex()) {
            val root = tempDir.resolve("escape-$index")
            writeProject(root, mapOf("Good.java" to good))
            val descriptor = root.resolve("src/main/resources/fabric.mod.json")
            val original = descriptor.readText()
            val escaped = kotlinx.serialization.json.JsonPrimitive(path)
            for (field in listOf(""""mixins":[{"config":$escaped}]""", """"accessWidener":$escaped""", """"icon":$escaped""",
                """"jars":[{"file":$escaped}]""")) {
                descriptor.writeText("""{"id":"sample",$field}""")
                assertRefused(root)
            }
            descriptor.writeText(original)
            val build = root.resolve("build.gradle")
            val script = build.readText()
            for (kind in listOf("resources", "java")) {
                build.writeText(script + "sourceSets.main.$kind.srcDirs += ['$path']\n")
                assertRefused(root)
            }
        }
        val root = tempDir.resolve("links")
        writeProject(root, mapOf("Good.java" to good))
        val res = root.resolve("src/main/resources")
        Files.createSymbolicLink(res.resolve("alias.json"), external)
        res.resolve("fabric.mod.json").writeText("""{"mixins":["alias.json"]}""")
        assertRefused(root)
        Files.delete(res.resolve("alias.json"))
        Files.createSymbolicLink(root.resolve("linked"), tempDir)
        res.resolve("fabric.mod.json").writeText("""{"id":"linked"}""")
        root.resolve("build.gradle").toFile().appendText("sourceSets.main.resources.srcDirs += ['linked']\n")
        assertRefused(root)
    }

    @Test
    fun `both Java orders and final validation refuse without publishing any bytes`() {
        for (reverse in listOf(false, true)) {
            val project = tempDir.resolve("two-$reverse")
            val bad = "import net.minecraft.TracingExecutor; class Bad { TracingExecutor exec; }"
            writeProject(project, mapOf("A.java" to if (reverse) bad else good, "Z.java" to if (reverse) good else bad))
            assertRefused(project, "refuse-unsupported")
        }
        val project = tempDir.resolve("validation")
        writeProject(project, mapOf("Good.java" to good))
        Files.createDirectories(project.resolve("src/main/kotlin")).resolve("Bad.kt").writeText("class Bad")
        assertRefused(project, "Kotlin")
    }

    @Test
    fun `mid publication failure rolls back and successful apply leaves sentinel intact`() {
        val external = tempDir.resolve("outside.json")
        external.writeText("""{"compatibilityLevel":"JAVA_25"}""")
        val project = tempDir.resolve("safe")
        writeProject(project, mapOf("Good.java" to good))
        val binary = project.resolve("opaque.bin")
        Files.write(binary, byteArrayOf(0, 13, 10, -1))
        val before = snapshot()
        val preview = Pipeline(passes(), dryRun = true).run(project)
        assertEquals(0, preview.totalErrors, preview.passResults.toString())
        assertTrue(preview.totalChanges > 0)
        assertEquals(before, snapshot())
        var fired = false
        val faultySdk = fixtureSdk(stagedPipeline = true) { count ->
            if (count == 1) {
                fired = true
                throw java.io.IOException("injected failure")
            }
        }
        val faultyResult = Pipeline(passes(faultySdk)).run(project)
        assertTrue(fired && faultyResult.totalErrors == 1 && faultyResult.totalChanges == 0, faultyResult.passResults.toString())
        assertEquals(before, snapshot())
        val out = tempDir.resolve("out")
        com.modporter.core.pipeline.ProjectCopy.copy(project, out)
        assertEquals(0, Pipeline(passes()).run(out).totalErrors)
        assertEquals(0, Pipeline(passes()).run(project).totalErrors)
        assertEquals(out.resolve("build.gradle").readText(), project.resolve("build.gradle").readText())
        assertEquals(before["outside.json"], snapshot()["outside.json"])
        assertTrue(Files.readAllBytes(binary).contentEquals(byteArrayOf(0, 13, 10, -1)))
    }

    @Test
    fun `shared or opaque dependency consumers refuse independent of order`() {
        for ((i, consumer) in listOf("org.other:lib:", "net.fabricmc.fabric-api:fabric-api:").withIndex()) {
            for (reverse in listOf(false, true)) {
                val root = tempDir.resolve("shared-$i-$reverse")
                writeProject(root, emptyMap())
                val build = root.resolve("build.gradle")
                val loader = "implementation \"net.fabricmc:fabric-loader:\${project.shared}\""
                val second = "implementation \"$consumer\${project.shared}\""
                val lines = listOf(loader, second)
                build.writeText(build.readText() + "dependencies {\n" +
                    (if (reverse) lines.reversed() else lines).joinToString("\n") + "\n}\n")
                root.resolve("gradle.properties").toFile().appendText("shared=0.18.4\n")
                assertRefused(root, "gradle-properties")
            }
        }
        val opaque = tempDir.resolve("opaque")
        writeProject(opaque, emptyMap())
        opaque.resolve("settings.gradle").writeText("println providers.gradleProperty('loader_version').get()\n")
        assertRefused(opaque, "gradle-properties")
    }

    @Test
    fun `metadata cannot discard bounds or alternatives and absence of lock is blocking`() {
        val root = tempDir.resolve("predicate")
        writeProject(root, emptyMap())
        assertRefused(root, "MISSING_TARGET_SDK", Fabric2612To1211SdkContext(null))
        val metadata = root.resolve("src/main/resources/fabric.mod.json")
        for (predicate in listOf(""""fabricloader":"<0.16"""", """"minecraft":">=26.1.2 <99"""",
            """"minecraft":["26.1.2","99"]""", """"java":"<99"""")) {
            metadata.writeText("""{"id":"example","depends":{$predicate}}""")
            assertRefused(root, "fabric-mod-json")
        }
    }

    @Test
    fun `Unix and Windows roots are redacted in both reports`() {
        val generator = com.modporter.report.ReportGenerator()
        val md = tempDir.resolve("report.md")
        val json = tempDir.resolve("report.json")
        for (host in listOf("/private/secret-root", """C:\Users\secret-root""", "D:/secret-root",
            """\\server\secret-root""")) {
            val file = Path.of("$host/a.java")
            val message = "cannot read $host/a.java"
            val rawPass = com.modporter.core.pipeline.PassResult(
                "test", listOf(com.modporter.core.pipeline.Change(file, 1, message, host, host,
                    com.modporter.core.pipeline.Confidence.MEDIUM, "demo")), errors = listOf(message),
                skipped = listOf(message), notes = listOf(com.modporter.core.pipeline.ReportNote("test", message)),
                refusals = listOf(com.modporter.core.pipeline.RuleRefusal("demo", file, 1, message)),
                fallbacks = listOf(com.modporter.core.pipeline.RuleFallback("demo", file, 1, message)),
            )
            val result = com.modporter.core.pipeline.PipelineResult(
                listOf(Fabric2612To1211ProjectFiles.redactReport(tempDir, rawPass)), true
            )
            generator.generate(result, md)
            generator.generateRuleReport(result, json)
            kotlinx.serialization.json.Json.parseToJsonElement(json.readText())
            for (report in listOf(md, json)) {
                assertFalse("secret-root" in report.readText(), report.readText())
                assertTrue("a.java" in report.readText())
            }
        }
    }

    @Test
    fun `a guarded read cannot substitute another receiver or lose branch effects`() {
        val root = tempDir.resolve("guarded")
        writeProject(root, mapOf("Guard.java" to """
            import net.minecraft.server.level.ServerLevel;
            class Guard {
                boolean read(Object level) {
                    return level instanceof ServerLevel ? other().getGameRules().get(key()) : true;
                }
            }
        """.trimIndent()))
        assertRefused(root, "game-rules")
    }

    @Test
    fun `custom codecs and nested UI attributes remain byte identical`() {
        val root = tempDir.resolve("codec")
        writeProject(root, emptyMap())
        val recipe = Files.createDirectories(root.resolve("src/main/resources/data/example/recipe")).resolve("widget.json")
        val custom = """{"type":"demo:widget","ui":{"attribute":"max_health"}}"""
        recipe.writeText(custom)
        val data = Files.createDirectories(root.resolve("src/main/resources/data/example/enchantment")).resolve("widget.json")
        data.writeText("""{"effects":{"minecraft:attributes":[{"attribute":"max_health","ui":{"attribute":"max_health"}}]}}""")
        assertEquals(0, Pipeline(passes()).run(root).totalErrors)
        assertEquals(custom, recipe.readText())
        assertEquals(1, Regex("generic.max_health").findAll(data.readText()).count())
        assertTrue(""""attribute": "max_health"""" in data.readText())
    }

    @Test
    fun `widener exact misses never retry by arity or trust absent members`() {
        val table = Fabric2612To1211MappingTable(
            mojToYarnClass = mapOf("net.minecraft.Example" to "net.minecraft.Mapped"),
            ambiguousClasses = emptySet(), mojToYarnField = emptyMap(), unchangedFields = emptySet(),
            ambiguousFields = emptySet(), mojToYarnMethod = mapOf(Triple("net.minecraft.Example", "f", 1) to "g"),
            unchangedMethods = emptySet(), ambiguousMethods = emptySet(),
            mojMethodExactDesc = listOf("(I)V", "(J)V").associate { Triple("net.minecraft.Example", "f", it) to "g" },
            sourceHierarchy = emptyMap(), sourceFieldTypes = emptyMap(), sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(), targetClasses = setOf("net.minecraft.Mapped"),
            targetMembers = setOf(Triple("net/minecraft/Mapped", "g", "(I)V")),
        )
        val root = tempDir.resolve("widener")
        writeProject(root, emptyMap())
        val widener = root.resolve("src/main/resources/demo.accesswidener")
        val header = "accessWidener v2 official\naccessible method net/minecraft/Example f "
        for (value in listOf("accessWidener v2", "", "wrong v2 official") +
            listOf("(Ljava/lang/String;)V", "(I)", "(I)VX", "([)V", "(J)V").map { header + it }) {
            widener.writeText(value)
            assertRefused(root, "access-widener", fixtureSdk(table))
        }
        widener.writeText(header + "(I)V")
        assertEquals(0, Pipeline(passes(fixtureSdk(table))).run(root).totalErrors)
        assertTrue("Mapped\tg\t(I)V" in widener.readText())
    }

    @Test
    fun `renamed mappings and duplicate loader providers do not establish an SDK identity`() {
        fun artifact(name: String, body: String): String {
            val file = tempDir.resolve(name)
            java.util.zip.ZipOutputStream(Files.newOutputStream(file)).use {
                it.putNextEntry(java.util.zip.ZipEntry("fabric.mod.json"))
                it.write(body.toByteArray())
                it.closeEntry()
            }
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))
            return """{"path":"$name","sha256":"${java.util.HexFormat.of().formatHex(hash)}"}"""
        }
        val descriptor = """{"id":"fabricloader","version":"0.16.10"}"""
        val first = artifact("provider.jar", descriptor)
        val second = artifact("duplicate.jar", descriptor)
        val renamed = artifact("yarn-1.21.1+build.3-v2.jar", """{"id":"other","version":"1"}""")
        val source = artifact("source.jar", "source")
        val target = artifact("target.jar", "target")
        val route = com.modporter.routes.MigrationRoutes.get("fabric-26.1.2-to-fabric-1.21.1")!!
        val context = com.modporter.routes.MigrationContext(
            route, com.modporter.platforms.PlatformProfiles.get(route.source), com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val lock = tempDir.resolve("sdk-lock.json")
        lock.writeText("""{"schema":"modporter.sdk-pair.v1","route":"${route.id}","source":$source,"target":$target,
            "sourceClasspath":[],"targetClasspath":[$first,$second,$renamed]}""")
        val sdk = Fabric2612To1211SdkContext(com.modporter.registry.SdkPair.resolve(lock, context)!!, stagedPipeline = true)
        kotlin.test.assertFailsWith<IllegalArgumentException> { sdk.targetModsById }
        val root = tempDir.resolve("renamed")
        writeProject(root, emptyMap())
        assertRefused(root, "MISSING_TARGET_SDK", sdk)
    }

    @Test
    fun `shared GradleDslParser preserves quoted examples and comments while refusing conditional and unbalanced DSL`() {
        val quoted = tempDir.resolve("quoted-examples")
        writeProject(quoted, emptyMap())
        val commentExample = "// Example: id 'net.fabricmc.fabric-loom' version '1.17.21' and options.release = 25"
        val stringExample = """ext.docNote = "id 'net.fabricmc.fabric-loom' version '1.17.21'; JavaVersion.VERSION_25""""
        quoted.resolve("build.gradle").toFile().appendText("$commentExample\n$stringExample\n")
        quoted.resolve("settings.gradle").writeText(
            """
            // Comment: net.fabricmc.fabric-loom
            pluginManagement {
                plugins {
                    id 'net.fabricmc.fabric-loom' version '1.17.21'
                }
            }
            ext.note = 'net.fabricmc.fabric-loom'
            """.trimIndent() + "\n"
        )
        val ok = Pipeline(passes()).run(quoted)
        assertEquals(0, ok.totalErrors, ok.passResults.toString())
        val updatedBuild = quoted.resolve("build.gradle").readText()
        assertTrue(commentExample in updatedBuild, updatedBuild)
        assertTrue(stringExample in updatedBuild, updatedBuild)
        assertTrue("id 'net.fabricmc.fabric-loom-remap' version '1.18.2'" in updatedBuild, updatedBuild)
        val updatedSettings = quoted.resolve("settings.gradle").readText()
        assertTrue("// Comment: net.fabricmc.fabric-loom" in updatedSettings, updatedSettings)
        assertTrue("ext.note = 'net.fabricmc.fabric-loom'" in updatedSettings, updatedSettings)
        assertTrue("id 'net.fabricmc.fabric-loom-remap' version '1.17.21'" in updatedSettings, updatedSettings)

        val conditional = tempDir.resolve("conditional-dep")
        writeProject(conditional, emptyMap())
        conditional.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom' version '1.17.21'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                if (project.hasProperty("alt")) {
                    implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                }
            }
            """.trimIndent() + "\n"
        )
        assertRefused(conditional, "gradle-properties")

        val unbalanced = tempDir.resolve("unbalanced-dsl")
        writeProject(unbalanced, emptyMap())
        unbalanced.resolve("build.gradle").writeText("plugins {\n    id 'net.fabricmc.fabric-loom' version '1.17.21'\n")
        assertRefused(unbalanced)
    }

    @Test
    fun `failed publication clears match credit and retry reports the preview exactly once`() {
        val root = tempDir.resolve("retry")
        writeProject(root, mapOf("Good.java" to good))
        val initial = snapshot()
        var failOnce = true
        val sdk = fixtureSdk(stagedPipeline = true) { count ->
            if (count == 2 && failOnce) {
                failOnce = false
                throw java.io.IOException("injected second install failure")
            }
        }
        val stages = passes(sdk)
        val preview = Pipeline(stages, dryRun = true).run(root)
        assertEquals(0, preview.totalErrors, preview.passResults.toString())
        assertTrue(preview.totalChanges > 0 && failOnce)
        assertEquals(initial, snapshot())

        val pipeline = Pipeline(stages)
        val failed = pipeline.run(root)
        assertFalse(failOnce)
        assertEquals(1, failed.totalErrors)
        assertTrue(failed.passResults.all { it.changes.isEmpty() && it.acceptedMatches.isEmpty() })
        assertEquals(initial, snapshot())

        val retry = pipeline.run(root)
        assertEquals(0, retry.totalErrors, retry.passResults.toString())
        assertTrue(retry.passResults.dropLast(1).all { it.changes.isEmpty() && it.acceptedMatches.isEmpty() })
        val published = retry.passResults.last()
        assertEquals(preview.passResults.last().changes, published.changes)
        assertEquals(preview.passResults.last().acceptedMatches, published.acceptedMatches)
        assertEquals(1, published.acceptedMatches.count { it == "fabric.b2612.gradle-wrapper" })
        val declared = stages.flatMap { it.registeredRuleIds }.toSet()
        assertTrue(published.acceptedMatches.all { it in declared })
        assertTrue(published.changes.all { it.ruleId in declared })
        assertTrue(published.ruleOutcomes().all { it.registered })
        assertFalse(initial == snapshot())
    }

    @Test
    fun `cleanup fault preserves installed changes and reports a warning`() {
        val root = tempDir.resolve("cleanup")
        writeProject(root, mapOf("Good.java" to good))
        val properties = root.resolve("gradle.properties")
        val before = properties.readText()
        val sdk = fixtureSdk(stagedPipeline = true, beforeCleanup = { throw java.io.IOException("cleanup") })
        val result = Pipeline(passes(sdk)).run(root)
        assertEquals(0, result.totalErrors)
        assertTrue(result.totalChanges > 0 && properties.readText() != before)
        assertTrue(result.passResults.last().notes.any { it.section == "Cleanup warning" })
    }

    @Test
    fun `between-pass byte changes and same-content replacements veto publication`() {
        for (replace in listOf(false, true)) {
            val root = tempDir.resolve("stale-$replace")
            writeProject(root, mapOf("Good.java" to good))
            val stages = passes()
            assertEquals(0, stages.first().apply(root).errorCount)
            val file = root.resolve("gradle.properties")
            if (replace) {
                val copy = Files.copy(file, root.resolve("copy"))
                Files.move(copy, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } else file.writeText(file.readText() + "# concurrent edit")
            val prior = snapshot()
            assertEquals(0, stages[1].apply(root).errorCount)
            val result = stages.last().apply(root)
            assertTrue(result.errors.any { "changed since analysis" in it } && result.changes.isEmpty())
            assertEquals(prior, snapshot())
        }
    }
}

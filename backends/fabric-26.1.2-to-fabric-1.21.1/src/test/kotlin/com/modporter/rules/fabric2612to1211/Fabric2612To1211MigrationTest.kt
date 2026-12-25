package com.modporter.rules.fabric2612to1211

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
        val ctx = Fabric2612To1211SdkContext(null)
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
        val ctx = Fabric2612To1211SdkContext(null)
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
        val ctx = Fabric2612To1211SdkContext(null)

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
        val ctx = Fabric2612To1211SdkContext(null)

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
        val ctx = Fabric2612To1211SdkContext(null)
        val vRes = Fabric2612To1211ValidationPass(ctx).apply(proj)
        assertTrue(vRes.refusals.size >= 2, "Expected refusals for leftover Identifier and clientboundPlay: ${vRes.refusals}")
    }

    @Test
    fun `reverses proven Util TracingExecutor and unused IntegratedServer init mixins while refusing non-lossless uses`() {
        val ctx = Fabric2612To1211SdkContext(null)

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
        val ctx = Fabric2612To1211SdkContext(null)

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
    }
}

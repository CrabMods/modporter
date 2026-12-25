package com.modporter.rules.fabric1211to1201

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1211To1201MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeProject(root: Path, javaFiles: Map<String, String>) {
        Files.createDirectories(root.resolve("src/main/resources"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.7.0-bin.zip\n" +
                "distributionSha256Sum=84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae\n"
        )
        root.resolve("gradle.properties").writeText(
            "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\nfabric_version=0.116.7+1.21.1\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom-remap' version '1.18.2'
            }
            java.sourceCompatibility = JavaVersion.VERSION_21
            java.targetCompatibility = JavaVersion.VERSION_21
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.release = 21
            }
            """.trimIndent() + "\n"
        )
        root.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo1211","version":"1.0.0","mixins":["demo1211.mixins.json"],"depends":{"fabricloader":">=0.18.4","minecraft":"~1.21.1","java":">=21"}}"""
        )
        root.resolve("src/main/resources/demo1211.mixins.json").writeText(
            """{"required":true,"package":"com.synth.demo1211.mixin","compatibilityLevel":"JAVA_21","mixins":["ConnectMixin"],"client":[]}"""
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    @Test
    fun `backports reversible Yarn 1_21_1 project to Yarn 1_20_1 cleanly`() {
        val proj = tempDir.resolve("native-1211")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo1211/DemoMod.java" to """
                    package com.synth.demo1211;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.component.DataComponentTypes;
                    import net.minecraft.component.type.FoodComponent;
                    import net.minecraft.entity.effect.StatusEffectInstance;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.tooltip.TooltipData;
                    import net.minecraft.item.tooltip.TooltipType;
                    import net.minecraft.text.PlainTextContent;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    public class DemoMod {
                        public static final Identifier ID = Identifier.of("demo1211", "ping");
                        public static final Identifier PARSED = Identifier.of("demo1211:pong");
                        public static final Identifier VANILLA = Identifier.ofVanilla("stone");
                        public Object empty() { return PlainTextContent.EMPTY; }
                        public Text colored() { return Text.literal("err").withColor(0xFF0000); }
                        public boolean debugOn(MinecraftClient mc) { return mc.getDebugHud().shouldShowDebugHud(); }
                        public boolean isAdv(TooltipType t) { return t.isAdvanced(); }
                        public TooltipData passData(TooltipData d) { return d; }
                        public int inspectFood(ItemStack stack) {
                            if (!stack.contains(DataComponentTypes.FOOD)) return 0;
                            if (stack.get(DataComponentTypes.FOOD).canAlwaysEat()) return 1;
                            FoodComponent food = stack.get(DataComponentTypes.FOOD);
                            int total = food.canAlwaysEat() ? food.nutrition() : 0;
                            for (FoodComponent.StatusEffectEntry e : food.effects()) {
                                total += e.effect().getEffectType().value().hashCode();
                            }
                            return total;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo1211/mixin/ConnectMixin.java" to """
                    package com.synth.demo1211.mixin;
                    import java.util.List;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.tooltip.TooltipType;
                    import net.minecraft.network.ClientConnection;
                    import net.minecraft.server.PlayerManager;
                    import net.minecraft.server.network.ConnectedClientData;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(PlayerManager.class)
                    public class ConnectMixin {
                        @Inject(method = "onPlayerConnect", at = @At("TAIL"))
                        public void onJoin(ClientConnection conn, ServerPlayerEntity player, ConnectedClientData clientData, CallbackInfo ci) {
                            System.out.println(player.getName());
                        }
                        @Inject(method = "getTooltip(Lnet/minecraft/item/Item${'$'}TooltipContext;Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/item/tooltip/TooltipType;)Ljava/util/List;", at = @At("TAIL"))
                        public void onTip(Item.TooltipContext itemContext, PlayerEntity player, TooltipType type, CallbackInfoReturnable<List<?>> cir) {
                            if (type.isAdvanced()) cir.getReturnValue();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1211To1201SdkContext(null)
        val gRes = Fabric1211To1201GradleBuildPass(ctx).apply(proj)
        assertEquals(0, gRes.errorCount, "Unexpected gradle refusals: ${gRes.refusals}")
        val aRes = Fabric1211To1201TypedApiPass(ctx).apply(proj)
        assertEquals(0, aRes.errorCount, "Unexpected api refusals: ${aRes.refusals}")
        val vRes = Fabric1211To1201ValidationPass(ctx).apply(proj)
        assertEquals(0, vRes.errorCount, "Unexpected validation refusals: ${vRes.refusals}")

        val mod = proj.resolve("src/main/java/com/synth/demo1211/DemoMod.java").readText()
        assertTrue(mod.contains("new Identifier(\"demo1211\", \"ping\")"), mod)
        assertTrue(mod.contains("new Identifier(\"demo1211:pong\")"), mod)
        assertTrue(mod.contains("new Identifier(\"minecraft\", \"stone\")"), mod)
        assertTrue(mod.contains("TextContent.EMPTY"), mod)
        assertTrue(mod.contains("Text.literal(\"err\").styled(style -> style.withColor(0xFF0000))"), mod)
        assertTrue(mod.contains("mc.options.debugEnabled"), mod)
        assertTrue(mod.contains("import net.minecraft.client.item.TooltipContext;"), mod)
        assertTrue(mod.contains("import net.minecraft.client.item.TooltipData;"), mod)
        assertTrue(mod.contains("import net.minecraft.item.FoodComponent;"), mod)
        assertTrue(mod.contains("stack.getItem().isFood()"), mod)
        assertTrue(mod.contains("stack.getItem().getFoodComponent().isAlwaysEdible()"), mod)
        assertTrue(mod.contains("stack.getItem().getFoodComponent()"), mod)
        assertTrue(mod.contains("food.isAlwaysEdible()"), mod)
        assertTrue(mod.contains("food.getHunger()"), mod)
        assertTrue(mod.contains("food.getStatusEffects()"), mod)
        assertTrue(mod.contains("Pair<StatusEffectInstance, Float> e"), mod)
        assertTrue(mod.contains("e.getFirst().getEffectType().hashCode()"), mod)
        assertFalse(mod.contains("DataComponentTypes"), mod)
        assertFalse(mod.contains("PlainTextContent"), mod)

        val mix = proj.resolve("src/main/java/com/synth/demo1211/mixin/ConnectMixin.java").readText()
        assertFalse(mix.contains("ConnectedClientData"), mix)
        assertTrue(mix.contains("onJoin(ClientConnection conn, ServerPlayerEntity player, CallbackInfo ci)"), mix)
        assertTrue(mix.contains("getTooltip(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/client/item/TooltipContext;)Ljava/util/List;"), mix)
        assertTrue(mix.contains("onTip(PlayerEntity player, TooltipContext type,"), mix)

        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'fabric-loom' version '1.8.13'"), build)
        assertTrue(build.contains("JavaVersion.VERSION_17"), build)
        assertTrue(build.contains("options.release = 17"), build)
        assertTrue(proj.resolve("gradle.properties").readText().contains("minecraft_version=1.20.1"))
        assertTrue(proj.resolve("gradle.properties").readText().contains("yarn_mappings=1.20.1+build.10"))
        assertTrue(proj.resolve("src/main/resources/demo1211.mixins.json").readText().contains("\"JAVA_17\""))
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"~1.20.1\""), fmj)
        assertTrue(fmj.contains("\">=17\""), fmj)
    }

    @Test
    fun `preserves shadowed user types comments strings and unrelated methods`() {
        val proj = tempDir.resolve("guard-1211")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo1211/Guard.java" to """
                    package com.synth.demo1211;
                    import net.minecraft.util.Identifier;
                    public class Guard {
                        // Identifier.of("comment", "ignored")
                        static class Identifier {
                            static Identifier of(String a, String b) { return new Identifier(); }
                        }
                        public Identifier userId() { return Identifier.of("u", "x"); }
                        public String literal() { return "PlainTextContent.EMPTY"; }
                        public net.minecraft.util.Identifier realMcId() { return net.minecraft.util.Identifier.of("demo", "ok"); }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1211To1201SdkContext(null)
        assertEquals(0, Fabric1211To1201TypedApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric1211To1201ValidationPass(ctx).apply(proj).errorCount)
        val out = proj.resolve("src/main/java/com/synth/demo1211/Guard.java").readText()
        assertTrue(out.contains("// Identifier.of(\"comment\", \"ignored\")"), out)
        assertTrue(out.contains("return Identifier.of(\"u\", \"x\");"), out)
        assertTrue(out.contains("return \"PlainTextContent.EMPTY\";"), out)
        assertTrue(out.contains("new net.minecraft.util.Identifier(\"demo\", \"ok\")"), out)
    }

    @Test
    fun `explicitly refuses non-FOOD DataComponents CustomPayload Java 21 syntax and used ConnectedClientData`() {
        val ctx = Fabric1211To1201SdkContext(null)

        val compProj = tempDir.resolve("refuse-component")
        writeProject(
            compProj,
            mapOf(
                "com/synth/demo1211/BadComp.java" to """
                    package com.synth.demo1211;
                    import net.minecraft.component.DataComponentTypes;
                    import net.minecraft.item.ItemStack;
                    public class BadComp {
                        public Object name(ItemStack s) { return s.get(DataComponentTypes.CUSTOM_NAME); }
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric1211To1201TypedApiPass(ctx).apply(compProj).refusals
                .any { it.ruleId == "fabric.b1211.refuse-unsupported-1211-feature" && it.reason.contains("NON_LOSSLESS_FEATURE") }
        )

        val payloadProj = tempDir.resolve("refuse-payload")
        writeProject(
            payloadProj,
            mapOf(
                "com/synth/demo1211/BadPayload.java" to """
                    package com.synth.demo1211;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    import net.minecraft.network.packet.CustomPayload;
                    public class BadPayload {
                        public void init() { PayloadTypeRegistry.playS2C(); }
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric1211To1201TypedApiPass(ctx).apply(payloadProj).refusals
                .any { it.ruleId == "fabric.b1211.refuse-unsupported-1211-feature" }
        )

        val java21Proj = tempDir.resolve("refuse-java21")
        writeProject(
            java21Proj,
            mapOf(
                "com/synth/demo1211/BadJava21.java" to """
                    package com.synth.demo1211;
                    import java.util.SequencedCollection;
                    public class BadJava21 {
                        public Object f(Object x) {
                            return switch (x) {
                                case String s -> s.length();
                                default -> 0;
                            };
                        }
                        public SequencedCollection<String> seq;
                    }
                """.trimIndent(),
            ),
        )
        val j21Res = Fabric1211To1201TypedApiPass(ctx).apply(java21Proj)
        assertTrue(j21Res.refusals.size >= 2, "Expected refusals for switch pattern and SequencedCollection: ${j21Res.refusals}")

        val usedCdProj = tempDir.resolve("refuse-used-cd")
        writeProject(
            usedCdProj,
            mapOf(
                "com/synth/demo1211/mixin/UsedCdMixin.java" to """
                    package com.synth.demo1211.mixin;
                    import net.minecraft.network.ClientConnection;
                    import net.minecraft.server.PlayerManager;
                    import net.minecraft.server.network.ConnectedClientData;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(PlayerManager.class)
                    public class UsedCdMixin {
                        @Inject(method = "onPlayerConnect", at = @At("TAIL"))
                        public void onJoin(ClientConnection conn, ServerPlayerEntity player, ConnectedClientData clientData, CallbackInfo ci) {
                            System.out.println(clientData.syncedOptions());
                        }
                    }
                """.trimIndent(),
            ),
        )
        assertTrue(
            Fabric1211To1201TypedApiPass(ctx).apply(usedCdProj).refusals
                .any { it.ruleId == "fabric.b1211.refuse-unsupported-1211-feature" && it.reason.contains("ConnectedClientData") }
        )
    }

    @Test
    fun `backports pack_mcmeta to pack_format 15 and refuses overlays or official mappings`() {
        val ctx = Fabric1211To1201SdkContext(null)

        val ok = tempDir.resolve("pack-ok")
        writeProject(ok, emptyMap())
        ok.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":48,"supported_formats":{"min_inclusive":34,"max_inclusive":48},"description":"Ok"}}""")
        assertEquals(0, Fabric1211To1201GradleBuildPass(ctx).apply(ok).errorCount)
        val txt = ok.resolve("src/main/resources/pack.mcmeta").readText().replace(Regex("\\s+"), "")
        assertTrue(txt.contains("\"pack_format\":15"), txt)
        assertFalse(txt.contains("supported_formats"), txt)

        val overlay = tempDir.resolve("pack-overlay")
        writeProject(overlay, emptyMap())
        overlay.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":48,"description":"O"},"overlays":{"entries":[]}}""")
        assertTrue(Fabric1211To1201GradleBuildPass(ctx).apply(overlay).refusals.any { it.ruleId == "fabric.b1211.pack-mcmeta" })

        val official = tempDir.resolve("official-input")
        writeProject(official, emptyMap())
        official.resolve("build.gradle").writeText("plugins { id 'net.fabricmc.fabric-loom-remap' version '1.18.2' }\ndependencies { mappings loom.officialMojangMappings() }\n")
        assertTrue(Fabric1211To1201GradleBuildPass(ctx).apply(official).refusals.any { it.reason.contains("UNSUPPORTED_LOADER_API") })

        // Kotlin mod source (.kt) MUST be refused fail-closed
        val ktProj = tempDir.resolve("kotlin-1211")
        writeProject(ktProj, emptyMap())
        val ktFile = ktProj.resolve("src/main/kotlin/com/synth/demo1211/DemoKtMod.kt")
        Files.createDirectories(ktFile.parent)
        ktFile.writeText("package com.synth.demo1211\nclass DemoKtMod\n")
        val ktRes = Fabric1211To1201ValidationPass(ctx).apply(ktProj)
        assertTrue(ktRes.refusals.any { it.reason.contains("UNSUPPORTED_LOADER_API") && it.reason.contains("Kotlin") }, "${ktRes.refusals}")
    }

    @Test
    fun `parses Tiny v2 leading-tab Yarn 1_21_1 to 1_20_1 fields and methods accurately`() {
        val jarsDir = tempDir.resolve("sdk-1211-1201/jars")
        Files.createDirectories(jarsDir)
        val dummySrc = jarsDir.resolve("minecraft-1.21.1-yarn.jar")
        val dummyTgt = jarsDir.resolve("minecraft-1.20.1-yarn.jar")
        val srcYarn = jarsDir.resolve("yarn-1.21.1+build.3-v2.jar")
        val tgtYarn = jarsDir.resolve("yarn-1.20.1+build.10-v2.jar")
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
            srcYarn,
            mapOf(
                "mappings/mappings.tiny" to (
                    "tiny\t2\t0\tintermediary\tnamed\n" +
                        "c\tnet/minecraft/class_100\tnet/minecraft/NewName\n" +
                        "\tf\tI\tfield_1\tnewField\n" +
                        "\tm\t(I)V\tmethod_1\tnewMethod\n"
                    )
            ),
        )
        writeZip(
            tgtYarn,
            mapOf(
                "mappings/mappings.tiny" to (
                    "tiny\t2\t0\tintermediary\tnamed\n" +
                        "c\tnet/minecraft/class_100\tnet/minecraft/OldName\n" +
                        "\tf\tI\tfield_1\toldField\n" +
                        "\tm\t(I)V\tmethod_1\toldMethod\n"
                    )
            ),
        )
        val table = Fabric1211To1201MappingTable.load(dummySrc, dummyTgt, listOf(srcYarn), listOf(tgtYarn))
        assertEquals("net.minecraft.OldName", table.yarn1211To1201Class["net.minecraft.NewName"])
        assertEquals(
            Fabric1211To1201MappingTable.MemberLookup.Renamed("oldField"),
            table.lookupField("net.minecraft.NewName", "newField"),
        )
        assertEquals(
            Fabric1211To1201MappingTable.MemberLookup.Renamed("oldMethod"),
            table.lookupMethod("net.minecraft.NewName", "newMethod", 1),
        )
    }

    @Test
    fun `refuses hardcoded dependency coordinate missing from target 1_20_1 SDK lock`() {
        val proj = tempDir.resolve("missing-hardcoded-dep-1211")
        writeProject(proj, emptyMap())
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.8-SNAPSHOT'
            }
            dependencies {
                minecraft "com.mojang:minecraft:1.21.1"
                mappings "net.fabricmc:yarn:1.21.1+build.3:v2"
                modImplementation "net.fabricmc:fabric-loader:0.16.10"
                modImplementation "com.terraformersmc:modmenu:11.0.3"
            }
            """.trimIndent() + "\n"
        )
        // SDK lock contains fabricloader only (no modmenu target JAR) -> MUST refuse hardcoded modmenu coord
        val sdkCtx = Fabric1211To1201SdkContext(
            sdkPair = null,
            targetModsOverride = mapOf(
                "fabricloader" to Fabric1211To1201SdkContext.ModInfo("fabricloader", "0.16.10", proj.resolve("loader.jar")),
            ),
        )
        val res = Fabric1211To1201GradleBuildPass(sdkCtx).apply(proj)
        assertTrue(
            res.refusals.any { it.ruleId == "fabric.b1211.dependency-coord" && it.reason.contains("MISSING_TARGET_SDK") && it.reason.contains("modmenu") },
            "Expected MISSING_TARGET_SDK refusal for hardcoded modmenu coordinate: ${res.refusals}",
        )
    }
}

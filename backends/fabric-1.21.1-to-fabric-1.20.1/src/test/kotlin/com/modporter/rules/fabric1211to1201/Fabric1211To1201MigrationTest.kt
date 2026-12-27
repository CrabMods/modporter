package com.modporter.rules.fabric1211to1201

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
    fun `lowers client datagen without inheriting server arguments or deleting generated resources`() {
        val root = tempDir.resolve("datagen")
        writeProject(root, emptyMap())
        val build = root.resolve("build.gradle")
        val unrelated = """
            // fabricApi { configureDataGeneration { client = false } }
            def example = '''fabricApi.configureDataGeneration { client = false }'''
            other.fabricApi.configureDataGeneration { client = false }
        """.trimIndent()
        val input = (build.readText() + unrelated + "\n" + """
            fabricApi {
                configureDataGeneration {
                    client = true
                    modId = "demo1211"
                    strictValidation = true
                }
            }
        """.trimIndent()).replace("\n", "\r\n")
        build.writeText(input)
        val pass = Fabric1211To1201GradleBuildPass(Fabric1211To1201SdkContext(null))
        val preview = pass.analyze(root)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertEquals(input, build.readText())
        assertTrue(preview.changes.any { it.ruleId == "fabric.b1211.loom-datagen" })
        assertEquals(0, pass.apply(root).errorCount)
        val output = build.readText()
        assertTrue(output.contains(unrelated.replace("\n", "\r\n")), output)
        assertFalse(output.replace("\r\n", "").contains('\n'))
        assertFalse(output.contains("client = true"))
        assertFalse(output.contains("clean"))
        for (text in listOf(
            "loom.runs.create('datagen')", "inherit(project.loom.runs.getByName('client'))",
            "property('fabric-api.datagen')", "property('fabric-api.datagen.modid', \"demo1211\")",
            "property('fabric-api.datagen.strict-validation', 'true')", "runDir('run/datagen')",
            "property('fabric-api.datagen.output-dir', project.file('src/main/generated').absolutePath)",
            "sourceSets.main.resources.srcDir('src/main/generated')", "exclude('.cache/**')",
            "tasks.named('runDatagen') { outputs.dir('src/main/generated') }",
        )) assertTrue(text in output, output)
        assertEquals(0, pass.apply(root).errorCount)
        assertEquals(output, build.readText())
    }

    @Test
    fun `handles literal server datagen and leaves other owners and existing settings alone`() {
        val pass = Fabric1211To1201GradleBuildPass(Fabric1211To1201SdkContext(null))
        val root = tempDir.resolve("server-data")
        writeProject(root, emptyMap())
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "fabricApi.configureDataGeneration { client = false; addToResources = false }\n")
        assertEquals(0, pass.apply(root).errorCount)
        assertTrue("inherit(project.loom.runs.getByName('server'))" in build.readText())
        assertFalse("resources.srcDir" in build.readText())
        assertFalse("fabric-api.datagen.modid" in build.readText())
        assertFalse("strict-validation" in build.readText())

        val untouched = tempDir.resolve("other-data")
        writeProject(untouched, emptyMap())
        val other = untouched.resolve("build.gradle")
        val original = "other.fabricApi.configureDataGeneration { client = true }\n" +
            "fabricApi { configureDataGeneration { modId = 'demo1211' } }\n"
        other.writeText(other.readText() + original)
        assertEquals(0, pass.apply(untouched).errorCount)
        assertTrue(other.readText().endsWith(original))
    }

    @Test
    fun `refuses ambiguous and dynamic datagen before editing any project files`() {
        val valid = "fabricApi { configureDataGeneration { client = true } }"
        val invalid = listOf(
            "client = project.useClient", "client = true && enabled", "client = true; client = false",
            "client = true; createSourceSet = true", "client = true; createRunConfiguration = false",
            "client = true; modId = project.name", "client = true; outputDirectory = file('generated')",
            "client = true /* preserve me */", "client.set(true)",
        ).map { valid.replace("client = true", it) } + listOf(
            "$valid\n$valid", "def fabricApi = other\n$valid", "subprojects {\n$valid\n}",
            "fabricApi.configureDataGeneration() { client = true }", "if (enabled) $valid",
            "if (enabled)\n$valid", "$valid.doSomething()",
        )
        for ((n, body) in invalid.withIndex()) {
            val proj = tempDir.resolve("ambiguous-$n")
            writeProject(proj, rewritableJava)
            val file = proj.resolve("build.gradle")
            file.writeText(file.readText() + body)
            assertAtomicRefusal(proj, "fabric.b1211.loom-datagen")
        }
    }

    private val rewritableJava = mapOf("Demo.java" to """
        import net.minecraft.util.Identifier;
        class Demo { Identifier id = Identifier.of("demo1211", "ping"); }
    """.trimIndent())

    private fun assertAtomicRefusal(root: Path, rule: String) {
        fun snapshot() = Files.walk(root).use { paths ->
            paths.filter { Files.isRegularFile(it) }.toList().associateWith { it.readText() }
        }
        val before = snapshot()
        val ctx = Fabric1211To1201SdkContext(null)
        val passes = listOf(
            Fabric1211To1201GradleBuildPass(ctx), Fabric1211To1201TypedApiPass(ctx), Fabric1211To1201ValidationPass(ctx),
        )
        for (dryRun in listOf(true, false)) {
            val result = Pipeline(passes, dryRun = dryRun).run(root)
            val build = result.passResults.single()
            assertTrue(build.refusals.any { it.ruleId == rule }, before[root.resolve("build.gradle")])
            assertEquals(0, result.totalChanges)
            assertTrue(build.acceptedMatches.isEmpty())
            assertEquals(listOf(PassSkipReason.EARLIER_FAILURE, PassSkipReason.EARLIER_FAILURE),
                result.unrunPasses.map { it.reason })
            assertEquals(before, snapshot())
        }
    }

    @Test
    fun `late resource refusal discards staged datagen and build edits`() {
        val root = tempDir.resolve("datagen-overlay")
        writeProject(root, rewritableJava)
        val file = root.resolve("build.gradle")
        file.writeText(file.readText() + "fabricApi.configureDataGeneration { client = true }\n")
        root.resolve("src/main/resources/pack.mcmeta").writeText(
            """{"pack":{"pack_format":48,"description":"Demo"},"overlays":{"entries":[]}}"""
        )
        assertAtomicRefusal(root, "fabric.b1211.pack-mcmeta")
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

    @Test
    fun `literal mappings follow the paired Yarn artifacts and leave unrelated coordinates alone`() {
        val root = tempDir.resolve("literal-yarn")
        writeProject(root, emptyMap())
        val build = root.resolve("build.gradle")
        val literal = "net.fabricmc:yarn:1.21.1+build.3:v2"
        val script = build.readText().replace(Regex("(?m)^    mappings .*"), "    mappings(\"$literal\") // pin") +
            "// mappings '$literal'\nother.mappings('$literal')\ndef note = \"mappings '$literal'\"\n"
        build.writeText(script)
        fun artifact(name: String): String {
            val file = tempDir.resolve(name)
            java.util.zip.ZipOutputStream(Files.newOutputStream(file)).use {
                it.putNextEntry(java.util.zip.ZipEntry("marker"))
                it.write(name.toByteArray())
                it.closeEntry()
            }
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))
            return """{"path":"$name","sha256":"${java.util.HexFormat.of().formatHex(hash)}"}"""
        }
        val lock = tempDir.resolve("sdk-lock.json")
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-fabric-1.20.1")!!
        val context = com.modporter.routes.MigrationContext(
            route, com.modporter.platforms.PlatformProfiles.get(route.source), com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val src = artifact("source.jar")
        val dst = artifact("target.jar")
        val from = artifact("yarn-1.21.1+build.3-v2.jar")
        val to = artifact("yarn-1.20.1+build.9-v2.jar")
        fun pass(targets: String): Fabric1211To1201GradleBuildPass {
            lock.writeText("""{"schema":"modporter.sdk-pair.v1","route":"fabric-1.21.1-to-fabric-1.20.1",
                "source":$src,"target":$dst,"sourceClasspath":[$from],"targetClasspath":[$targets]}""")
            val pair = com.modporter.registry.SdkPair.resolve(lock, context)!!
            return Fabric1211To1201GradleBuildPass(Fabric1211To1201SdkContext(pair, emptyMap()))
        }
        root.resolve("gradle.properties").writeText("minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\n")
        for (targets in listOf("", "$to," + artifact("yarn-1.20.1+build.10-v2.jar"))) {
            val failed = pass(targets).apply(root)
            assertTrue(failed.refusals.any { it.ruleId == "fabric.b1211.literal-yarn" })
            assertEquals(0, failed.changeCount)
            assertEquals(script, build.readText())
        }
        for (invalid in listOf(script.replace("build.3", "build.2"), script.replace("    mappings(", "    if (flag)\n    mappings("))) {
            build.writeText(invalid)
            val refused = pass(to).apply(root)
            assertTrue(refused.refusals.any { it.ruleId == "fabric.b1211.literal-yarn" })
            assertEquals(invalid, build.readText())
        }
        build.writeText(script)
        val result = pass(to).apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = build.readText()
        assertTrue("mappings(\"net.fabricmc:yarn:1.20.1+build.9:v2\") // pin" in output, output)
        assertTrue(output.endsWith(script.substringAfterLast("}\n")))
    }

    @Test
    fun `unproven literal Yarn declarations stop both preview and apply without mutation`() {
        val pin = "mappings 'net.fabricmc:yarn:1.21.1+build.3:v2'"
        for ((index, site) in listOf(pin, "$pin\n    $pin", "if (flag) { $pin }", "$pin + suffix").withIndex()) {
            val root = tempDir.resolve("refuse-pin-$index")
            writeProject(root, rewritableJava)
            val file = root.resolve("build.gradle")
            file.writeText(file.readText().replace(Regex("(?m)^    mappings .*"), "    $site"))
            assertAtomicRefusal(root, "fabric.b1211.literal-yarn")
        }
    }
}

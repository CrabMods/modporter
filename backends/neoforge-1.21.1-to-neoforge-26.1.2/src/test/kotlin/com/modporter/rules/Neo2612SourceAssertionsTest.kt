package com.modporter.rules

import com.github.javaparser.JavaParser
import com.modporter.core.pipeline.Change
import com.modporter.rules.neoforge1211to2612.Neo2612SourceAssertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612SourceAssertionsTest {
    @TempDir lateinit var project: Path

    @Test
    fun `initial value and game registrations come from the original input`() {
        project.resolve("gradle.properties").writeText("mod_id=demo\n")
        val main = project.resolve("src/main/java/example/Tests.java")
        val registrar = project.resolve("src/main/java/com/modporter/generated/demo/v2612/gametest/LegacyGameTests.java")
        val test = project.resolve("src/test/java/example/SourceChecks.java")
        test.parent.createDirectories()
        val original = """
            package example;
            import net.minecraft.gametest.framework.GameTest;
            import net.minecraft.client.gui.components.CycleButton;
            class Tests {
                static final int LIMIT = 5_000;
                static final String TEMPLATE = "empty";
                @GameTest(template = TEMPLATE, timeoutTicks = LIMIT, batch = "slow")
                public static void slow_case() {
                    CycleButton.builder(Names::display).withValues(values).withInitialValue(current);
                }
            }
        """.trimIndent()
        val registration = """
            Holder<?> batch2 =
                event.registerEnvironment(net.minecraft.resources.Identifier.parse("demo:slow"));
            test(event, "demo:slow_case", batch2, "demo:empty", 5000, 0, true);
        """.trimIndent()
        test.writeText("""
            import org.junit.jupiter.api.Test;
            class SourceChecks {
                @Test void verify() {
                    String java = read("src/main/java/example/Tests.java");
                    assertContains(java, "timeoutTicks = LIMIT");
                    assertContains(java, "batch = \"slow\"");
                    assertTrue(java.contains("CycleButton.builder(Names::display)"));
                }
            }
        """.trimIndent())
        val parser = JavaParser()
        val inputs = mapOf(main to (original to parser.parse(original).result.get()))
        fun transform(reg: String): String {
            val outputs = mutableMapOf(main to "CycleButton.builder(Names::display, current);", registrar to reg)
            Neo2612SourceAssertions.plan(project, parser, inputs, outputs, mutableListOf())
            return outputs.getValue(test)
        }
        val translated = transform(registration)
        assertTrue("CycleButton.builder(Names::display, current)" in translated)
        assertTrue("LegacyGameTests.java" in translated && "5000," in translated, translated)
        assertTrue("timeoutTicks = LIMIT" !in translated && parser.parse(translated).isSuccessful)
        assertTrue("timeoutTicks = LIMIT" in transform(registration.replace("5000", "50")))
        assertTrue("batch = " in transform(registration.replace("demo:slow\"", "demo:other\"")))
    }

    @Test
    fun `model contracts inspect runtime selectors without changing their expected models`() {
        val test = project.resolve("src/test/java/example/ModelChecks.java")
        test.parent.createDirectories()
        test.writeText("""
            import org.junit.jupiter.api.Test;
            class ModelChecks {
                static final Path MODELS = ROOT.resolve("assets").resolve("demo").resolve("models").resolve("item");
                @Test void verify() {
                    JsonObject input = readObject(MODELS.resolve(id + ".json"));
                    JsonArray rows = array(input, "overrides", "models");
                    for (JsonElement value : rows) {
                        JsonObject predicate = object(value, "predicate", "key");
                        int number = predicate.get("custom_model_data").getAsInt();
                        assertEquals(expected.get(number), string(value, "model", "model"));
                    }
                }
            }
        """.trimIndent())
        val parser = JavaParser()
        val out = mutableMapOf<Path,String>()
        Neo2612SourceAssertions.plan(project, parser, emptyMap(), out, mutableListOf())
        val translated = out.getValue(test)
        assertTrue(parser.parse(translated).isSuccessful, translated)
        assertTrue("modporterReadModelWithOverrides(MODELS.resolve(id" in translated)
        assertTrue("assertEquals(expected.get(number), string(value, \"model\", \"model\"))" in translated)
        assertTrue("minecraft:range_dispatch" in translated && "intValueExact()" in translated)
    }

    @Test
    fun `translated probes still test exact API calls and ignore unrelated and negative assertions`() {
        val main = project.resolve("src/main/java/example/Renderer.java")
        val test = project.resolve("src/test/java/example/Contract.java")
        test.parent.createDirectories()
        val before = """
            package example;
            import net.minecraft.client.renderer.LightTexture;
            import net.minecraft.client.renderer.Sheets;
            import net.minecraft.client.gui.GuiGraphics;
            class Renderer {
                void draw(GuiGraphics graphics) {
                    int value = LightTexture.FULL_BRIGHT;
                    graphics.renderItem(this.icon, x + 8, y + 6);
                    Sheets.translucentCullBlockSheet();
                }
            }
        """.trimIndent()
        val generated = "com.modporter.generated.demo.v2612.client.model.LegacyRenderTypes.translucentCullBlockSheet()"
        val target = before.replace("LightTexture.FULL_BRIGHT", "net.minecraft.util.LightCoordsUtil.FULL_BRIGHT")
            .replace("graphics.renderItem(", "graphics.item(").replace("Sheets.translucentCullBlockSheet()", generated)
        val assertion = """
            package example;
            import org.junit.jupiter.api.Test;
            class Contract {
                static final Path SOURCE = Paths.get("src","main","java","example","Renderer.java");
                static final Pattern SHEET = Pattern.compile("Sheets\\.translucentCullBlockSheet\\(\\)");
                @Test void verify() {
                    String code = TestSourceUtils.readSource(SOURCE);
                    String text = TestSourceUtils.readSource("unrelated/Renderer.java");
                    assertTrue(code.contains("LightTexture.FULL_BRIGHT"));
                    assertTrue(code.contains("graphics.renderItem(this.icon, x + 8, y + 6)"));
                    assertTrue(SHEET.matcher(code).find());
                    assertFalse(code.contains("LightTexture.FULL_BRIGHT"));
                    assertTrue(text.contains("LightTexture.FULL_BRIGHT"));
                }
            }
        """.trimIndent()
        test.writeText(assertion)
        val parser = JavaParser()
        val input = mapOf(main to (before to parser.parse(before).result.get()))
        val changes = mutableListOf<Change>()
        val updates = mutableMapOf(main to target)
        Neo2612SourceAssertions.plan(project, parser, input, updates, changes)
        assertEquals(3, changes.size)
        val out = updates.getValue(test)
        assertTrue("code.contains(\"graphics.item(this.icon, x + 8, y + 6)\")" in out)
        assertTrue("code.contains(\"net.minecraft.util.LightCoordsUtil.FULL_BRIGHT\")" in out)
        assertTrue("assertFalse(code.contains(\"LightTexture.FULL_BRIGHT\"))" in out)
        assertTrue("text.contains(\"LightTexture.FULL_BRIGHT\")" in out)
        val pattern = parser.parse(out).result.get().findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java)
            .single { "LegacyRenderTypes" in it.asString() }.asString().toRegex()
        assertTrue(pattern.containsMatchIn(target))
        assertTrue(!pattern.containsMatchIn(before))
        val wrong = mutableMapOf(main to target.replace("x + 8", "x + 9"))
        Neo2612SourceAssertions.plan(project, parser, input, wrong, mutableListOf())
        assertTrue("graphics.renderItem(this.icon, x + 8, y + 6)" in wrong.getValue(test))
    }

    @Test
    fun `canonical formatting and generic 26_1_2 API moves translate helper and loop probes fail-closed`() {
        project.resolve("gradle.properties").writeText("mod_id=demo\n")
        val serviceA = project.resolve("src/main/java/example/ServiceA.java")
        val serviceB = project.resolve("src/main/java/example/ServiceB.java")
        val client = project.resolve("src/main/java/example/ClientHooks.java")
        val test = project.resolve("src/test/java/example/GenericContractTest.java")
        serviceA.parent.createDirectories()
        test.parent.createDirectories()

        val beforeA = """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.entity.Entity;
            public class ServiceA {
                void spawn(ServerLevel level, Player player, Entity target) {
                    var e = TYPE.get().create(level);
                    player.startRiding(e, true);
                    wrap(new Item.Properties(), arg);
                    if(!level.isClientSide&&target.hurt(null, 1f)) e.getTags();
                    tag.putString("OriginKey", id());
                }
            }
        """.trimIndent()
        val afterA = """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.entity.Entity;
            public class ServiceA {
                void spawn(ServerLevel level, Player player, Entity target) {
                    var e = TYPE.get().create(level, net.minecraft.world.entity.EntitySpawnReason.LOAD);
                    player.startRiding(e, true, true);
                    wrap(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id)), arg);
                    if (!level.isClientSide() && target.hurtOrSimulate(null, 1f))
                        e.entityTags();
                    tag.putString("OriginKey", id());
                }
            }
        """.trimIndent()

        val beforeB = """
            package example;
            public class ServiceB {
                void spawn(ServerLevel level) {
                    var e = TYPE.get().create(level);
                }
            }
        """.trimIndent()
        val afterB = """
            package example;
            public class ServiceB {
                void spawn(ServerLevel level) {
                    var e = TYPE.get().create(level, net.minecraft.world.entity.EntitySpawnReason.LOAD);
                }
            }
        """.trimIndent()

        val beforeClient = """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.client.Screenshot;
            import com.mojang.blaze3d.platform.NativeImage;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
            import org.spongepowered.asm.mixin.gen.Invoker;
            public class ClientHooks {
                ResourceLocation tex;
                @Invoker("keyPress") abstract void invokeKey();
                void draw(GuiGraphics graphics, TextureManager mgr, Input input, Camera camera) {
                    if (ok) RenderSystem.enableBlend();
                    graphics.flush();
                    var shot = Screenshot.takeScreenshot(null);
                    byte[] raw = shot.asByteArray();
                    fn(NativeImage::getPixelsRGBA);
                    var r = mgr.getTexture(tex, null) == MissingTextureAtlasSprite.getTexture();
                    var far = getDepthFar();
                    var frustum = event.getFrustum();
                    input.shiftKeyDown = KEY.isDown();
                    registerKey(GLFW.GLFW_KEY_UNKNOWN, "key.categories.demo");
                    level.registryAccess().registry(Registries.DIMENSION);
                    send(new ClientboundSetCarriedItemPacket(0));
                }
            }
        """.trimIndent()
        val afterClient = """
            package example;
            import net.minecraft.client.gui.GuiGraphicsExtractor;
            import net.minecraft.client.renderer.texture.TextureManager;
            import com.mojang.blaze3d.platform.NativeImage;
            import net.minecraft.resources.Identifier;
            import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
            public class ClientHooks {
                Identifier tex;
                @org.spongepowered.asm.mixin.gen.Invoker("keyPress") abstract void invokeKey();
                void draw(GuiGraphicsExtractor graphics, TextureManager mgr, Input input, Camera camera) {
                    if (ok) com.modporter.generated.demo.v2612.client.LegacyRenderSystem.enableBlend();
                    graphics.nextStratum();
                    var shot = com.modporter.generated.demo.v2612.client.LegacyClientImages.takeScreenshot(null);
                    byte[] raw = com.modporter.generated.demo.v2612.client.LegacyTextures.asPngByteArray(shot);
                    fn(NativeImage::getPixelsABGR);
                    var r = com.modporter.generated.demo.v2612.client.LegacyTextures.getTexture(mgr, tex, null) == com.modporter.generated.demo.v2612.client.LegacyTextures.missingTexture();
                    var far = getGameRenderState().levelRenderState.cameraRenderState.depthFar;
                    var frustum = event.getLevelRenderState().cameraRenderState.cullFrustum;
                    com.modporter.generated.demo.v2612.client.LegacyClientInput.setShift(input, KEY.isDown());
                    registerKey(GLFW.GLFW_KEY_UNKNOWN, com.modporter.generated.demo.v2612.client.LegacyClientUiCompat.keyCategory("demo", "key.categories.demo"));
                    level.registryAccess().lookup(Registries.DIMENSION);
                    send(new ClientboundSetHeldSlotPacket(0));
                }
            }
        """.trimIndent()

        val testSrc = """
            package example;
            import org.junit.jupiter.api.Test;
            import java.nio.file.*;
            import java.util.List;
            import static org.junit.jupiter.api.Assertions.*;
            class GenericContractTest {
                private static final Path ROOT = Path.of("").toAbsolutePath();
                private static String read(String rel) throws Exception {
                    return Files.readString(ROOT.resolve(rel));
                }
                private static void assertOrdered(String s, String... needles) {
                    int prev = -1;
                    for (String n : needles) {
                        int cur = s.indexOf(n);
                        assertTrue(cur > prev);
                        prev = cur;
                    }
                }
                @Test void checksAllApis() throws Exception {
                    checkHelpers();
                    String cli = Files.readString(Path.of("src/main/java/example/ClientHooks.java"));
                    assertTrue(cli.contains("@Invoker(\"keyPress\")"));
                    assertTrue(cli.contains("if (ok) RenderSystem.enableBlend()"));
                    assertTrue(cli.contains("graphics.flush()"));
                    assertTrue(cli.contains("Screenshot.takeScreenshot"));
                    assertTrue(cli.contains("shot.asByteArray()"));
                    assertTrue(cli.contains("NativeImage::getPixelsRGBA"));
                    assertTrue(cli.contains("mgr.getTexture(tex, null) == MissingTextureAtlasSprite.getTexture()"));
                    assertTrue(cli.contains("getDepthFar()"));
                    assertTrue(cli.contains("event.getFrustum()"));
                    assertTrue(cli.contains("input.shiftKeyDown = KEY.isDown()"));
                    assertTrue(cli.contains("GLFW.GLFW_KEY_UNKNOWN, \"key.categories.demo\""));
                    assertTrue(cli.contains("registry(Registries.DIMENSION)"));
                    assertTrue(cli.contains("ClientboundSetCarriedItemPacket(0)"));
                    int idx = cli.indexOf("ResourceLocation tex;");
                    assertTrue(idx >= 0);
                    assertFalse(cli.contains("ClientboundSetCarriedItemPacket(0)"));
                    assertTrue(cli.indexOf("ClientboundSetCarriedItemPacket(0)") == -1);
                    for (String name : List.of("ServiceA", "ServiceB")) {
                        String svc = Files.readString(Path.of("src/main/java/example/" + name + ".java"));
                        assertOrdered(svc, "TYPE.get().create(level)");
                    }
                }
                private static void checkHelpers() throws Exception {
                    String a = read("src/main/java/example/ServiceA.java");
                    assertOrdered(a, "wrap(new Item.Properties(), arg)", "player.startRiding(e, true)");
                    assertTrue(a.contains("if(!level.isClientSide&&target.hurt(null, 1f)) e.getTags();"));
                    assertTrue(a.contains("tag.putString(\"OriginKey\", id());"));
                }
            }
        """.trimIndent()
        test.writeText(testSrc)

        val parser = JavaParser()
        val inputs = mapOf(
            serviceA to (beforeA to parser.parse(beforeA).result.get()),
            serviceB to (beforeB to parser.parse(beforeB).result.get()),
            client to (beforeClient to parser.parse(beforeClient).result.get())
        )
        val updates = mutableMapOf(
            serviceA to afterA,
            serviceB to afterB,
            client to afterClient
        )
        val changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, inputs, updates, changes)
        val out = updates.getValue(test)
        assertTrue(parser.parse(out).isSuccessful, out)
        assertTrue("@org.spongepowered.asm.mixin.gen.Invoker(\\\"keyPress\\\")" in out, out)
        assertTrue("if (ok) com.modporter.generated.demo.v2612.client.LegacyRenderSystem.enableBlend()" in out, out)
        assertTrue("graphics.nextStratum()" in out, out)
        assertTrue("LegacyClientImages.takeScreenshot" in out, out)
        assertTrue("LegacyTextures.asPngByteArray(shot)" in out, out)
        assertTrue("NativeImage::getPixelsABGR" in out, out)
        assertTrue("LegacyTextures.getTexture(mgr, tex, null) == com.modporter.generated.demo.v2612.client.LegacyTextures.missingTexture()" in out, out)
        assertTrue("getGameRenderState().levelRenderState.cameraRenderState.depthFar" in out, out)
        assertTrue("event.getLevelRenderState().cameraRenderState.cullFrustum" in out, out)
        assertTrue("LegacyClientInput.setShift(input, KEY.isDown())" in out, out)
        assertTrue("LegacyClientUiCompat.keyCategory(\\\"demo\\\", \\\"key.categories.demo\\\")" in out, out)
        assertTrue("lookup(Registries.DIMENSION)" in out, out)
        assertTrue("ClientboundSetHeldSlotPacket(0)" in out, out)
        assertTrue("Identifier tex;" in out, out)
        assertTrue("TYPE.get().create(level, net.minecraft.world.entity.EntitySpawnReason.LOAD)" in out, out)
        assertTrue("wrap(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id)), arg)" in out, out)
        assertTrue("player.startRiding(e, true, true)" in out, out)
        assertTrue("if (!level.isClientSide() && target.hurtOrSimulate(null, 1f))\\n            e.entityTags();" in out, out)
        assertTrue("OriginKey" in out, out)
        // Negative assertions stay untouched
        assertTrue("assertFalse(cli.contains(\"ClientboundSetCarriedItemPacket(0)\"))" in out, out)
        assertTrue("cli.indexOf(\"ClientboundSetCarriedItemPacket(0)\") == -1" in out, out)

        // Idempotency on pass 2
        val pass2Updates = updates.toMutableMap()
        val pass2Changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, inputs, pass2Updates, pass2Changes)
        assertTrue(pass2Changes.isEmpty(), "Expected idempotency, got: $pass2Changes")
        assertEquals(out, pass2Updates.getValue(test))
    }

    @Test
    fun `preserves CRLF spans and resolves instance final and local Path variables`() {
        val subjA = project.resolve("src/main/java/example/SubjA.java")
        val subjB = project.resolve("src/main/java/example/SubjB.java")
        val test = project.resolve("src/test/java/example/PathAndCrlfContractTest.java")
        subjA.parent.createDirectories()
        test.parent.createDirectories()

        val beforeA = "package example;\nclass SubjA {\n    void f(boolean ok) {\n        if (ok) a();\n        b();\n    }\n}\n"
        val afterA = "package example;\r\nclass SubjA {\r\n    void f(boolean ok) {\r\n        if (ok)\r\n            a();\r\n        b();\r\n    }\r\n}\r\n"
        val beforeB = "package example;\nclass SubjB {\n    void g() { ping(); pong(); }\n}\n"
        val afterB = "package example;\r\nclass SubjB {\r\n    void g() {\r\n        ping();\r\n        pong();\r\n    }\r\n}\r\n"

        val testSrc = """
            package example;
            import org.junit.jupiter.api.Test;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import static org.junit.jupiter.api.Assertions.assertTrue;
            class PathAndCrlfContractTest {
                private final Path instanceRoot = Path.of("").toAbsolutePath();
                @Test void verifiesCrlfAndPathRoots() throws Exception {
                    String a = Files.readString(instanceRoot.resolve("src/main/java/example/SubjA.java"));
                    assertTrue(a.contains("if (ok) a();\n        b();"));
                    var localRoot = java.nio.file.Path.of("");
                    var b = java.nio.file.Files.readString(localRoot.resolve("src/main/java/example/SubjB.java"));
                    assertTrue(b.contains("ping(); pong();"));
                }
            }
        """.trimIndent()
        test.writeText(testSrc)

        val parser = JavaParser()
        val inputs = mapOf(
            subjA to (beforeA to parser.parse(beforeA).result.get()),
            subjB to (beforeB to parser.parse(beforeB).result.get())
        )
        val updates = mutableMapOf(subjA to afterA, subjB to afterB)
        val changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, inputs, updates, changes)
        assertEquals(2, changes.size, "Expected 2 rewrites, got: $changes")
        val out = updates.getValue(test)
        assertTrue(parser.parse(out).isSuccessful, out)
        assertTrue("""a.contains("if (ok)\r\n            a();\r\n        b();")""" in out, out)
        assertTrue("""b.contains("ping();\r\n        pong();")""" in out, out)

        // Idempotency on pass 2
        val pass2Updates = updates.toMutableMap()
        val pass2Changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, inputs, pass2Updates, pass2Changes)
        assertTrue(pass2Changes.isEmpty(), "Expected idempotency, got: $pass2Changes")
        assertEquals(out, pass2Updates.getValue(test))
    }

    @Test
    fun `rewrites ModDevGradle vanilla source-JAR assertions with alpha-equivalent local matching and fails closed on API or non-bijective drift`() {
        val test = project.resolve("src/test/java/example/VanillaSourceContractTest.java")
        val ignoredOther = project.resolve("src/test/java/example/NonVanillaArchiveTest.java")
        test.parent.createDirectories()

        val testSrc = """
            package example;
            import org.junit.jupiter.api.Test;
            import java.nio.charset.StandardCharsets;
            import java.util.zip.ZipEntry;
            import java.util.zip.ZipFile;
            import static org.junit.jupiter.api.Assertions.*;
            class VanillaSourceContractTest {
                @Test void verifiesVanillaOrderingAndCalls() throws Exception {
                    try (ZipFile zip = new ZipFile("build/moddev/artifacts/neoforge-21.1.219-sources.jar")) {
                        ZipEntry entry = zip.getEntry("net/minecraft/network/syncher/SynchedEntityData.java");
                        assertNotNull(entry);
                        String source = new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8);
                        int start = source.indexOf("public void assignValues(");
                        assertTrue(start >= 0);
                        String body = source.substring(start, source.indexOf("\n    }", start));
                        assertTrue(body.contains("this.assignValue(dataitem, datavalue);"));
                        assertTrue(body.contains("this.entity.onSyncedDataUpdated(dataitem.getAccessor());"));
                        assertTrue(body.contains("this.entity.onSyncedDataUpdated(entries);"));
                        assertFalse(body.contains("this.assignValue(dataitem, datavalue);"));
                        assertEquals(-1, body.indexOf("this.assignValue(dataitem, datavalue);"));
                    }
                }
            }
        """.trimIndent()
        val ignoredSrc = """
            package example;
            import org.junit.jupiter.api.Test;
            import java.nio.charset.StandardCharsets;
            import java.util.zip.ZipEntry;
            import java.util.zip.ZipFile;
            import static org.junit.jupiter.api.Assertions.assertTrue;
            class NonVanillaArchiveTest {
                @Test void ignoresNonModDevOrNonMinecraftEntry() throws Exception {
                    try (ZipFile other = new ZipFile("build/libs/example-sources.jar")) {
                        ZipEntry e = other.getEntry("net/minecraft/network/syncher/SynchedEntityData.java");
                        String s = new String(other.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
                        assertTrue(s.contains("this.assignValue(dataitem, datavalue);"));
                    }
                    try (ZipFile neoOnly = new ZipFile("build/moddev/artifacts/neoforge-21.1.219-sources.jar")) {
                        ZipEntry e = neoOnly.getEntry("net/neoforged/neoforge/common/NeoForgeMod.java");
                        String s = new String(neoOnly.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
                        assertTrue(s.contains("this.assignValue(dataitem, datavalue);"));
                    }
                }
            }
        """.trimIndent()
        test.writeText(testSrc)
        ignoredOther.writeText(ignoredSrc)

        val parser = JavaParser()
        val updates = mutableMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, emptyMap(), updates, changes, "26.1.2.126")

        assertTrue(ignoredOther !in updates, "Non-ModDevGradle / non-minecraft archive assertions must stay untouched")
        val out = updates.getValue(test)
        assertTrue(parser.parse(out).isSuccessful, out)
        assertTrue("\"build/moddev/artifacts/minecraft-patched-26.1.2.126-sources.jar\"" in out, out)
        assertTrue("modporterIndexOfVanillaSnippet(source, \"public void assignValues(\", 0)" in out, out)
        assertTrue("(modporterIndexOfVanillaSnippet(body, \"this.assignValue(dataitem, datavalue);\", 0) >= 0)" in out, out)
        assertTrue("assertFalse(body.contains(\"this.assignValue(dataitem, datavalue);\"));" in out, out)
        assertTrue("assertEquals(-1, body.indexOf(\"this.assignValue(dataitem, datavalue);\"));" in out, out)

        // Idempotency on pass 2
        val pass2Updates = updates.toMutableMap()
        val pass2Changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, emptyMap(), pass2Updates, pass2Changes, "26.1.2.126")
        assertTrue(pass2Changes.isEmpty(), "Expected idempotency, got: $pass2Changes")
        assertEquals(out, pass2Updates.getValue(test))

        // Compile and run the generated helper in real javac/JVM to verify positive & fail-closed semantics
        val runtimeSrc = project.resolve("src/test/java/example/GeneratedMatcherExercise.java")
        val patchedBody = """
            public void assignValues(List<Object> items) {
                for (var item : items) {
                    var dataItem = findItem(item);
                    this.assignValue(dataItem, item);
                    this.entity.onSyncedDataUpdated(dataItem.getAccessor());
                }
                this.entity.onSyncedDataUpdated(items);
            }
        """.trimIndent()
        val helperDeclStart = out.indexOf("private static final java.util.Set<String> MODPORTER_JAVA_KEYWORDS")
        assertTrue(helperDeclStart > 0, out)
        val helperMethods = out.substring(helperDeclStart, out.lastIndexOf('}'))
        runtimeSrc.writeText(
            """
            package example;
            public class GeneratedMatcherExercise {
                $helperMethods
                public static void verify(String body) {
                    if (modporterIndexOfVanillaSnippet(body, "this.assignValue(dataitem, datavalue);", 0) < 0) {
                        throw new AssertionError("Expected alpha-equivalent match for assignValue locals");
                    }
                    if (modporterIndexOfVanillaSnippet(body, "this.entity.onSyncedDataUpdated(dataitem.getAccessor());", 0) < 0) {
                        throw new AssertionError("Expected alpha-equivalent match for member call on renamed local");
                    }
                    if (modporterIndexOfVanillaSnippet(body, "this.entity.onSyncedDataUpdated(entries);", 0) < 0) {
                        throw new AssertionError("Expected alpha-equivalent match for renamed collection local");
                    }
                    if (modporterIndexOfVanillaSnippet(body, "this.assignValue(dataitem, datavalue);\nthis.entity.onSyncedDataUpdated(dataitem.getAccessor());", 0) < 0) {
                        throw new AssertionError("Expected multi-line bijective match");
                    }
                    if (modporterIndexOfVanillaSnippet(body, "this.setValue(dataitem, datavalue);", 0) >= 0) {
                        throw new AssertionError("Renamed method must fail closed");
                    }
                    if (modporterIndexOfVanillaSnippet(body, "this.owner.onSyncedDataUpdated(dataitem.getAccessor());", 0) >= 0) {
                        throw new AssertionError("Renamed dot field must fail closed");
                    }
                    if (modporterIndexOfVanillaSnippet(body, "this.assignValue(dataitem, dataitem);", 0) >= 0) {
                        throw new AssertionError("Non-bijective two-to-one aliasing must fail closed");
                    }
                    if (modporterIndexOfVanillaSnippet(body, "this.assignValue(dataitem, null);", 0) >= 0) {
                        throw new AssertionError("Keyword/literal mismatch must fail closed");
                    }
                }
            }
            """.trimIndent()
        )
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        val classesDir = project.resolve("classes").also { it.createDirectories() }
        val exit = compiler.run(null, null, null, "-d", classesDir.toString(), runtimeSrc.toString())
        assertEquals(0, exit, "Generated helper failed to compile")
        // Invoke via tiny Java runner class to keep test reflection-free as well
        val runnerSrc = project.resolve("src/test/java/example/GeneratedMatcherRunner.java")
        runnerSrc.writeText(
            """
            package example;
            import java.nio.file.Files;
            import java.nio.file.Path;
            public class GeneratedMatcherRunner {
                public static void main(String[] args) throws Exception {
                    GeneratedMatcherExercise.verify(Files.readString(Path.of(args[0])));
                }
            }
            """.trimIndent()
        )
        assertEquals(0, compiler.run(null, null, null, "-cp", classesDir.toString(), "-d", classesDir.toString(), runnerSrc.toString()))
        val bodyFile = project.resolve("body.txt").apply { writeText(patchedBody) }
        val proc = ProcessBuilder(
            ProcessHandle.current().info().command().orElse("java"),
            "-cp", classesDir.toString(),
            "example.GeneratedMatcherRunner",
            bodyFile.toString()
        ).redirectErrorStream(true).start()
        val procText = proc.inputStream.bufferedReader().readText()
        assertEquals(0, proc.waitFor(), procText)
    }

    @Test
    fun `rewrites Path resolve toFile ModDevGradle source-JAR readers with inline getEntry and ordered indexOf checks`() {
        val test = project.resolve("src/test/java/example/PathResolveVanillaSourceTest.java")
        test.parent.createDirectories()
        val testSrc = """
            package example;
            import org.junit.jupiter.api.Test;
            import java.nio.file.Path;
            import static org.junit.jupiter.api.Assertions.assertTrue;
            class PathResolveVanillaSourceTest {
                private static final Path ROOT = Path.of("").toAbsolutePath();
                @Test void checksResolvedModDevSourcesOrdering() throws Exception {
                    try (var jar = new java.util.zip.ZipFile(ROOT.resolve(
                            "build/moddev/artifacts/neoforge-21.1.219-sources.jar").toFile())) {
                        String nativeSource = new String(jar.getInputStream(jar.getEntry(
                                "net/minecraft/network/syncher/SynchedEntityData.java")).readAllBytes(),
                                java.nio.charset.StandardCharsets.UTF_8);
                        String assign = nativeSource.substring(nativeSource.indexOf("public void assignValues("),
                                nativeSource.indexOf("private <T> void assignValue("));
                        assertTrue(assign.indexOf("this.assignValue(dataitem, datavalue);")
                                < assign.indexOf("this.entity.onSyncedDataUpdated(dataitem.getAccessor());"));
                        assertTrue(assign.indexOf("this.entity.onSyncedDataUpdated(dataitem.getAccessor());")
                                < assign.indexOf("this.entity.onSyncedDataUpdated(entries);"));
                    }
                }
            }
        """.trimIndent()
        test.writeText(testSrc)

        val parser = JavaParser()
        val updates = mutableMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, emptyMap(), updates, changes, "26.1.2.126")

        val out = updates.getValue(test)
        assertTrue(parser.parse(out).isSuccessful, out)
        assertTrue("\"build/moddev/artifacts/minecraft-patched-26.1.2.126-sources.jar\"" in out, out)
        assertEquals(
            6,
            Regex.escape("modporterIndexOfVanillaSnippet(").toRegex()
                .findAll(out.substringBefore("MODPORTER_JAVA_KEYWORDS"))
                .count(),
            out
        )
        assertTrue("modporterIndexOfVanillaSnippet(nativeSource, \"public void assignValues(\", 0)" in out, out)
        assertTrue("modporterIndexOfVanillaSnippet(nativeSource, \"private <T> void assignValue(\", 0)" in out, out)
        assertTrue("modporterIndexOfVanillaSnippet(assign, \"this.assignValue(dataitem, datavalue);\", 0)" in out, out)
        assertTrue("modporterIndexOfVanillaSnippet(assign, \"this.entity.onSyncedDataUpdated(dataitem.getAccessor());\", 0)" in out, out)
        assertTrue("modporterIndexOfVanillaSnippet(assign, \"this.entity.onSyncedDataUpdated(entries);\", 0)" in out, out)
        assertTrue("private static int modporterIndexOfVanillaSnippet(" in out, out)

        // Idempotency on pass 2
        val pass2Updates = updates.toMutableMap()
        val pass2Changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, emptyMap(), pass2Updates, pass2Changes, "26.1.2.126")
        assertTrue(pass2Changes.isEmpty(), "Expected idempotency, got: $pass2Changes")
        assertEquals(out, pass2Updates.getValue(test))
    }

    @Test
    fun `translates FMLEnvironment dist in lastIndexOf source probes and leaves unchanged checks alone`() {
        val mainFile = project.resolve("src/main/java/example/MainMod.java")
        val unchangedMain = project.resolve("src/main/java/example/UnchangedMod.java")
        mainFile.parent.createDirectories()
        val beforeMain = """
            package example;
            import net.neoforged.fml.loading.FMLEnvironment;
            public class MainMod {
                void init() {
                    if (FMLEnvironment.dist == Dist.CLIENT) { Compat.register("x"); }
                }
            }
        """.trimIndent()
        val afterMain = """
            package example;
            import net.neoforged.fml.loading.FMLEnvironment;
            public class MainMod {
                void init() {
                    if (FMLEnvironment.getDist() == Dist.CLIENT) { Compat.register("x"); }
                }
            }
        """.trimIndent()
        val unchangedSrc = """
            package example;
            import net.neoforged.fml.loading.FMLEnvironment;
            public class UnchangedMod {
                void init() {
                    if (FMLEnvironment.dist == Dist.CLIENT) { Compat.register("y"); }
                }
            }
        """.trimIndent()
        mainFile.writeText(beforeMain)
        unchangedMain.writeText(unchangedSrc)

        val test = project.resolve("src/test/java/example/DistProbeTest.java")
        test.parent.createDirectories()
        test.writeText("""
            package example;
            import org.junit.jupiter.api.Test;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import static org.junit.jupiter.api.Assertions.assertTrue;
            class DistProbeTest {
                private static String read(String path) throws Exception { return Files.readString(Path.of(path)); }
                @Test void clientGated() throws Exception {
                    String s = read("src/main/java/example/MainMod.java");
                    int reg = s.indexOf("Compat.register(");
                    int gate = s.lastIndexOf("if (FMLEnvironment.dist == Dist.CLIENT)", reg);
                    assertTrue(gate >= 0 && gate < reg);
                    String other = read("src/main/java/example/UnchangedMod.java");
                    assertTrue(other.lastIndexOf("if (FMLEnvironment.dist == Dist.CLIENT)") >= 0);
                }
            }
        """.trimIndent())

        val parser = JavaParser()
        val inputs = mapOf(
            mainFile to (beforeMain to parser.parse(beforeMain).result.get()),
            unchangedMain to (unchangedSrc to parser.parse(unchangedSrc).result.get())
        )
        val updates = mutableMapOf<Path, String>(mainFile to afterMain)
        val changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, inputs, updates, changes)

        val migrated = updates.getValue(test)
        assertTrue(migrated.contains("""s.lastIndexOf("if (FMLEnvironment.getDist() == Dist.CLIENT)", reg)"""), migrated)
        assertTrue(migrated.contains("""other.lastIndexOf("if (FMLEnvironment.dist == Dist.CLIENT)")"""), migrated)

        val pass2Updates = updates.toMutableMap()
        val pass2Changes = mutableListOf<Change>()
        Neo2612SourceAssertions.plan(project, parser, inputs, pass2Updates, pass2Changes)
        assertTrue(pass2Changes.isEmpty(), "Expected idempotency, got: $pass2Changes")
        assertEquals(migrated, pass2Updates.getValue(test))
    }
}

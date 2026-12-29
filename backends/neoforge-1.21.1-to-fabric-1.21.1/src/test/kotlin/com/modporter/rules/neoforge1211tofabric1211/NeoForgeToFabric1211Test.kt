package com.modporter.rules.neoforge1211tofabric1211

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import com.modporter.core.io.PhysicalFileIdentity
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NeoForgeToFabric1211Test {
    @TempDir
    lateinit var tempDir: Path

    private fun writeStubJar(jarPath: Path, entries: Map<String, String>) {
        Files.createDirectories(jarPath.parent)
        ZipOutputStream(Files.newOutputStream(jarPath)).use { zos ->
            if (entries.isEmpty()) {
                zos.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
                zos.write("Manifest-Version: 1.0\n".toByteArray())
                zos.closeEntry()
            } else {
                for ((name, text) in entries) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(text.toByteArray())
                    zos.closeEntry()
                }
            }
        }
    }

    private fun testTargetSdkClasspath(): List<Path> {
        val sdkDir = tempDir.resolve("_test-target-sdk")
        val yarnJar = sdkDir.resolve("yarn-1.21.1+build.3-v2.jar")
        val loaderJar = sdkDir.resolve("fabric-loader-0.18.4.jar")
        val apiJar = sdkDir.resolve("fabric-api-0.116.7+1.21.1.jar")
        if (!Files.isRegularFile(yarnJar)) {
            writeStubJar(yarnJar, emptyMap())
            writeStubJar(loaderJar, mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"fabricloader","version":"0.18.4"}"""))
            writeStubJar(apiJar, mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"fabric-api","version":"0.116.7+1.21.1"}"""))
        }
        return listOf(yarnJar, loaderJar, apiJar)
    }

    private fun testSdk(
        table: NeoForgeToFabricSdkContext.MappingTable? = null,
        deferFlushToFinalPass: Boolean = false,
    ): NeoForgeToFabricSdkContext =
        NeoForgeToFabricSdkContext(
            sdkPair = null,
            overrideMappingTable = table,
            deferFlushToFinalPass = deferFlushToFinalPass,
            overrideTargetClasspath = testTargetSdkClasspath(),
            fixtureSourceRoot = table?.let(::mappingFixtureSources),
        )

    // The mapping text describes names. Supply actual source declarations to the
    // symbol solver for tests of instance, generic and chained receivers.
    private fun mappingFixtureSources(table: NeoForgeToFabricSdkContext.MappingTable): Path {
        val root = Files.createTempDirectory(tempDir, "source-sdk-")
        fun declare(fqn: String, body: String) {
            val file = root.resolve(fqn.replace('.', '/') + ".java")
            Files.createDirectories(file.parent)
            file.writeText("package ${fqn.substringBeforeLast('.')}; public $body")
        }
        val classes = table.mojangToYarnClass.keys
        for (fqn in classes) {
            if ('$' in fqn || fqn.substringBeforeLast('.').substringAfterLast('.').first().isUpperCase()) continue
            val simple = fqn.substringAfterLast('.')
            val declaration = when (fqn) {
                "net.minecraft.test.Left", "net.minecraft.test.Right" -> "interface $simple { void probe(int i); }"
                "net.minecraft.test.Owner", "net.minecraft.other.Owner" -> "class Owner { public void probe() {} }"
                "net.minecraft.world.entity.monster.Slime" ->
                    "class Slime { public int ID_SIZE; public boolean isDealsDamage() { return true; } }"
                "net.minecraft.world.item.CreativeModeTab" -> """class CreativeModeTab {
                    public static Builder builder() { return null; }
                    public static class Builder {
                        public Builder title(String text) { return this; }
                        public CreativeModeTab build() { return null; }
                    }
                }"""
                "net.minecraft.world.level.block.state.BlockBehaviour" ->
                    "class BlockBehaviour { public static class Properties { public static Properties of() { return null; } } }"
                "net.minecraft.world.entity.LivingEntity" -> "class LivingEntity { public boolean hasImpulse; }"
                "net.minecraft.server.level.ServerLevel" -> "class ServerLevel { public java.util.List players() { return null; } }"
                "net.minecraft.world.phys.shapes.Shapes" ->
                    "class Shapes { public static VoxelShape or(VoxelShape first, VoxelShape... rest) { return first; } }"
                "net.minecraft.util.valueproviders.IntProvider" ->
                    "class IntProvider { public int sample(net.minecraft.util.RandomSource random) { return 1; } }"
                "net.minecraft.world.level.block.state.BlockState" -> """class BlockState {
                    public boolean is(net.minecraft.world.level.block.Block b) { return true; }
                    public boolean is(net.minecraft.tags.TagKey<?> tag) { return true; }
                }"""
                "net.minecraft.core.registries.Registries" ->
                    "class Registries { public static net.minecraft.resources.ResourceKey PLACEMENT_MODIFIER_TYPE; }"
                "com.mojang.blaze3d.vertex.PoseStack" -> """class PoseStack {
                    public void scale(float x, float y, float z) {}
                    public void mulPose(org.joml.Matrix4f matrix) {}
                    public void mulPose(org.joml.Quaternionf rotation) {}
                }"""
                "com.mojang.blaze3d.platform.InputConstants" -> "class InputConstants { public static int KEY_G; }"
                "net.minecraft.tags.TagKey" -> "class TagKey<T> {}"
                "net.minecraft.network.protocol.common.custom.CustomPacketPayload" -> "interface CustomPacketPayload {}"
                "net.minecraft.server.level.ServerPlayer" ->
                    "class ServerPlayer { public net.minecraft.server.network.ServerGamePacketListenerImpl connection; public float getYRot() { return 0; } public void stopSleepInBed(boolean a, boolean b) {} }"
                "net.minecraft.core.registries.BuiltInRegistries" ->
                    "class BuiltInRegistries { public static net.minecraft.core.Registry<net.minecraft.world.level.block.Block> BLOCK; public static net.minecraft.core.Registry PLACEMENT_MODIFIER_TYPE; }"
                "net.minecraft.core.Registry" ->
                    "class Registry<T> { public java.util.Optional<T> getOptional(net.minecraft.resources.ResourceLocation id) { return null; } }"
                "com.mojang.math.Axis" ->
                    "interface Axis { org.joml.Quaternionf rotationDegrees(float degrees); }"
                else -> "class $simple {}"
            }
            declare(fqn, declaration)
        }
        if (("net.minecraft.world.item.Item" to "appendHoverText") in table.methodsByOwnerAndName) {
            declare("net.minecraft.world.item.Item", """class Item {
                public Item(Object properties) {}
                public static class TooltipContext {}
                public void appendHoverText(ItemStack stack, TooltipContext ctx, java.util.List<Object> lines, TooltipFlag flag) {}
            }""")
        }
        if ("net.minecraft.world.entity.EntityType.Builder" in classes) {
            declare("net.minecraft.world.entity.EntityType", """class EntityType {
                public static class Builder<T> {
                    public static <T> Builder<T> of(Object a, Object b) { return null; }
                    public Builder<T> sized(float w, float h) { return this; }
                    public Builder<T> eyeHeight(float h) { return this; }
                    public Builder<T> clientTrackingRange(int r) { return this; }
                }
            }""")
        }
        if ("com.mojang.blaze3d.vertex.PoseStack" in classes) {
            declare("org.joml.Matrix4f", "class Matrix4f {}")
            declare("org.joml.Quaternionf",
                "class Quaternionf { public Quaternionf rotateAxis(float a, float x, float y, float z) { return this; } }")
        }
        return root
    }

    private fun snapshotProjectTree(root: Path): Map<String, String> {
        val out = sortedMapOf<String, String>()
        Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                val rel = root.relativize(file).toString().replace('\\', '/')
                out[rel] = file.readText()
            }
        }
        return out
    }

    private fun writeNeoForgeProject(
        root: Path,
        javaFiles: Map<String, String>,
        modsTomlExtra: String = "",
        accessTransformer: String? = null,
        coremodsJson: String? = null,
        mixinJson: String? = null,
    ) {
        val resDir = root.resolve("src/main/resources/META-INF")
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            mod_id=demo_mod
            mod_name=Demo Mod
            mod_version=1.2.3
            mod_group_id=com.example.demo
            mod_authors=Tester
            mod_license=MIT
            neo_version=21.1.230
            minecraft_version=1.21.1
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            neoForge {
                version = project.neo_version
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"

            [[mods]]
            modId="demo_mod"
            version="${'$'}{mod_version}"
            displayName="Demo Mod"
            authors="Tester"
            description='''Sample mod description'''

            [[dependencies.demo_mod]]
            modId="neoforge"
            type="required"
            versionRange="[21.1,)"
            side="BOTH"
            $modsTomlExtra
            """.trimIndent() + "\n"
        )
        if (accessTransformer != null) {
            resDir.resolve("accesstransformer.cfg").writeText(accessTransformer)
        }
        if (coremodsJson != null) {
            resDir.resolve("coremods.json").writeText(coremodsJson)
        }
        if (mixinJson != null) {
            root.resolve("src/main/resources/demo_mod.mixins.json").writeText(mixinJson)
        }
        for ((rel, body) in javaFiles) {
            val file = root.resolve("src/main/java/$rel")
            Files.createDirectories(file.parent)
            file.writeText(body)
        }
    }

    private fun loaderCallsProject(name: String, body: String): Path {
        val root = tempDir.resolve(name)
        writeNeoForgeProject(root, mapOf("demo/Calls.java" to """
            package demo;
            import net.minecraft.world.item.ItemStack;
            class Calls {
                static final String PREFIX = "net." + "neoforged.";
                static final String CONTAINER = PREFIX + "fml.ModContainer";
                static final String SAFE = "java.lang." + "String";
                static Object forName(String key) { return key; }
                Object getFoodProperties(Object player) { return player; }
                void check(ItemStack stack, Object player) throws Exception {
                    $body
                }
            }
        """.trimIndent()))
        return root
    }

    private fun itemStackMappings() = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
        "net.minecraft.world.item.ItemStack -> cuq:",
        "tiny\t2\t0\tofficial\tintermediary\nc\tcuq\tnet/minecraft/class_1799\n",
        "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_1799\tnet/minecraft/item/ItemStack\n",
    )

    @Test
    fun nestedHandlersRefuseDirectCallsAndReferencesAcrossUnitsBeforeRewriting() {
        val demo = "com/example/demo/Demo.java"
        for ((index, probe) in listOf(
            "static void probe() { Hooks.setup(null); }",
            "static void probe() { Demo.Hooks.screens(null); }",
            "static void probe() { setup(null); }",
            "static void probe() { accept(Demo.Hooks::setup); }",
            "static void probe() { accept(Demo.Hooks::screens); }",
        ).withIndex()) {
            val project = tempDir.resolve("caller-$index")
            val files = mutableMapOf(demo to nestedClientSource())
            if (index == 0) {
                files[demo] = nestedClientSource().replace("class Demo {", "class Demo { $probe")
            } else {
                val event = if ("setup" in probe) "fml.event.lifecycle.FMLClientSetupEvent"
                    else "neoforge.client.event.RegisterMenuScreensEvent"
                val staticImport = if (index == 2) "import static com.example.demo.Demo.Hooks.setup;" else ""
                files["com/example/demo/Probe.java"] = """
                    package com.example.demo;
                    $staticImport
                    class Probe {
                        static void accept(java.util.function.Consumer<net.neoforged.$event> callback) {}
                        $probe
                    }
                """.trimIndent()
            }
            writeNeoForgeProject(project, files)
            val before = snapshotProjectTree(project)
            val result = migration(project)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == "neo2fabric.api.refuse-unmapped-event"
            }, "$probe: $result")
            assertEquals(0, result.totalChanges)
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    @Test
    fun unrelatedSetupMethodsDoNotBlockNestedHandlerMigration() {
        val project = tempDir.resolve("unrelated-setup")
        writeNeoForgeProject(project, mapOf(
            "com/example/demo/Demo.java" to nestedClientSource(),
            "com/example/demo/Other.java" to """
                package com.example.demo;
                class Other {
                    static void setup(Object x) {}
                    static void probe() { Other.setup(null); }
                }
            """.trimIndent()
        ))
        val result = migration(project)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(project.resolve("src/main/java/com/example/demo/Other.java").readText().contains("Other.setup(null);"))
    }

    @Test
    fun memberEnumBuilderWinsEvenAlongsideARealStaticImportUse() {
        for (mixed in listOf(false, true)) {
            val project = tempDir.resolve("enum-$mixed")
            val file = "com/example/demo/Tabs.java"
            val real = if (mixed) "Object tab = builder().title(\"real\").build();" else ""
            writeNeoForgeProject(project, mapOf(file to """
                package com.example.demo;
                import static net.minecraft.world.item.CreativeModeTab.builder;
                class Tabs {
                    enum Kind { ONE; static int builder(){return 7;} int value(){return builder();} }
                    $real
                }
            """.trimIndent()))
            val result = NeoForgeToFabricMappingsPass(testSdk(tabMappings())).apply(project)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            val java = project.resolve("src/main/java").resolve(file).readText()
            assertTrue(java.contains("return builder();"), java)
            assertEquals(if (mixed) 1 else 0, java.split("FabricItemGroup.builder()").size - 1, java)
            assertFalse("import static net.minecraft" in java, java)
        }
    }

    @Test
    fun refusesParenthesizedOrderingAliasesAndBuilderEscapes() {
        for ((index, code) in listOf(
            "(builder()).withTabsBefore(key);",
            "var b = (builder()); var c = (b); (c).withTabsAfter(key);",
            "var b = builder(); b.build(); b.withTabsBefore(key);",
            "var b = builder(); use(b);",
            "return builder();",
            "var b = builder(); return (java.util.function.Supplier<Object>) () -> b;",
            "var b = builder(); b = another();",
            "use(CreativeModeTab::builder);"
        ).withIndex()) {
            val project = tempDir.resolve("order-$index")
            val body = if (code.startsWith("return")) code else "$code return null;"
            writeNeoForgeProject(project, mapOf("com/example/demo/Tabs.java" to """
                package com.example.demo;
                import net.minecraft.world.item.CreativeModeTab;
                import static net.minecraft.world.item.CreativeModeTab.builder;
                class Tabs { Object tab() { $body } }
            """.trimIndent()))
            val before = snapshotProjectTree(project)
            val result = NeoForgeToFabricMappingsPass(testSdk(tabMappings())).apply(project)
            assertTrue(result.refusals.any { it.ruleId == "neo2fabric.map.refuse-tab-order" }, "$code: $result")
            assertEquals(0, result.changeCount)
            assertEquals(before, snapshotProjectTree(project))
        }
        val project = tempDir.resolve("escaped-field")
        writeNeoForgeProject(project, mapOf("com/example/demo/Tabs.java" to """
            package com.example.demo;
            import static net.minecraft.world.item.CreativeModeTab.builder;
            class Tabs { Object field = builder().title("outside"); }
        """.trimIndent()))
        val before = snapshotProjectTree(project)
        val result = NeoForgeToFabricMappingsPass(testSdk(tabMappings())).apply(project)
        assertTrue(result.refusals.any { it.ruleId == "neo2fabric.map.refuse-tab-order" })
        assertEquals(before, snapshotProjectTree(project))
    }

    @Test
    fun safeBuilderAliasesMapOnlyTheBoundLocal() {
        val project = tempDir.resolve("safe-alias")
        val file = "com/example/demo/Tabs.java"
        writeNeoForgeProject(project, mapOf(file to """
            package com.example.demo;
            import static net.minecraft.world.item.CreativeModeTab.builder;
            class Tabs {
                Object tab() { var b = (builder()); var c = b; return (c).title("ok").build(); }
                void unrelated(Other b) { b.withTabsAfter(key); }
            }
        """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(testSdk(tabMappings())).apply(project)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val java = project.resolve("src/main/java").resolve(file).readText()
        assertTrue("(c).displayName(\"ok\").build()" in java, java)
        assertTrue("b.withTabsAfter(key)" in java, java)
    }

    private fun migration(project: Path): PipelineResult {
        val sdk = testSdk(tabMappings(), deferFlushToFinalPass = true)
        return Pipeline(listOf(
            NeoForgeToFabricGradleBuildPass(sdk), NeoForgeToFabricMappingsPass(sdk),
            NeoForgeToFabricApiPass(sdk), NeoForgeToFabricResourcePass(sdk)
        )).run(project)
    }

    private fun reports(result: PipelineResult, label: String): Pair<String, String> {
        val md = tempDir.resolve("$label.md")
        val json = tempDir.resolve("$label.json")
        ReportGenerator().apply {
            generate(result, md)
            generateRuleReport(result, json)
        }
        return md.readText() to json.readText()
    }

    @Test
    fun reportsArePortableAcrossDisjointRootsIncludingOwnershipExceptions() {
        fun run(label: String, veto: Boolean): Pair<String, String> {
            val project = tempDir.resolve("private-$label").resolve("project")
            writeNeoForgeProject(project, mapOf("com/example/demo/Demo.java" to nestedClientSource()),
                modsTomlExtra = if (!veto) "" else """
                    [[accessTransformers]]
                    file="${project.toUri()}password=PRIVATE_CANARY"
                """.trimIndent())
            val properties = project.resolve("gradle.properties")
            properties.writeText(properties.readText() + "org.gradle.java.home=$project\npassword=PRIVATE_CANARY\n")
            val result = migration(project)
            assertEquals(veto, result.totalErrors > 0, result.toString())
            assertTrue(result.passResults.flatMap { it.changes }.all { !it.file.isAbsolute })
            val output = reports(result, label)
            val (markdown, encoded) = output
            val expectedToml = Path.of("src", "main", "resources", "META-INF", "neoforge.mods.toml").toString()
            assertEquals("src/main/resources/META-INF/neoforge.mods.toml", expectedToml.replace(java.io.File.separatorChar, '/'))
            for (text in output.toList()) {
                assertFalse(
                    "private-" in text || "PRIVATE_CANARY" in text ||
                        tempDir.toString() in text || tempDir.toString().replace("\\", "\\\\") in text,
                    text
                )
            }
            if (veto) {
                assertTrue(expectedToml in markdown, markdown)
                val passes = Json.parseToJsonElement(encoded).jsonObject.getValue("passes").jsonArray
                val refusals = passes.flatMap { it.jsonObject.getValue("refusals").jsonArray }.map { it.jsonObject }
                assertTrue(
                    refusals.any { it.getValue("file").jsonPrimitive.content == expectedToml },
                    encoded
                )
            }
            return output
        }
        for (veto in listOf(true, false)) assertEquals(run("first-$veto", veto), run("second-$veto", veto))
    }

    @Test
    fun lateRefusalDiscardsCountsAndPreservesRuleIdentities() {
        val project = tempDir.resolve("late-veto")
        writeNeoForgeProject(project, mapOf("com/example/demo/Demo.java" to nestedClientSource()),
            accessTransformer = "public net.minecraft.world.item.Item *\n")
        val before = snapshotProjectTree(project)
        val result = migration(project)
        assertTrue(result.passResults.last().refusals.any { it.ruleId == "neo2fabric.res.refuse-access-transformer" }, result.toString())
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all { it.changes == 0 && it.hiddenChanges == 0 })
        val (markdown, json) = reports(result, "late")
        assertTrue("**Total changes**: 0" in markdown)
        assertTrue("neo2fabric.gradle.build-script" in json && "neo2fabric.res.refuse-access-transformer" in json)
        assertEquals(before, snapshotProjectTree(project))
    }

    @Test
    fun deferredChangesBecomeVisibleOnlyAfterPublication() {
        val project = tempDir.resolve("committed")
        writeNeoForgeProject(project, mapOf("com/example/demo/Demo.java" to nestedClientSource()))
        val before = snapshotProjectTree(project)
        val sdk = testSdk(deferFlushToFinalPass = true)
        val build = NeoForgeToFabricGradleBuildPass(sdk).apply(project)
        val api = NeoForgeToFabricApiPass(sdk).apply(project)
        assertEquals(0, build.changeCount + api.changeCount)
        assertEquals(before, snapshotProjectTree(project))
        val end = NeoForgeToFabricResourcePass(sdk).apply(project)
        assertTrue(end.refusals.isEmpty(), end.refusals.toString())
        val changes = (build.changes + api.changes + end.changes)
        assertEquals(1, changes.count { it.ruleId == "neo2fabric.gradle.build-script" })
        assertTrue(changes.any { it.ruleId == "neo2fabric.api.event-bridge" })
        assertTrue(changes.any { it.file.toString().replace('\\', '/') == "src/main/resources/fabric.mod.json" })
    }

    @Test
    fun refusesEaterHooksAndReflectiveLoaderLookupsBeforeWriting() {
        val reflection = "neo2fabric.map.refuse-loader-reflection"
        for ((index, case) in listOf(
            "stack.getFoodProperties(player);" to "neo2fabric.map.refuse-neoforge-extension",
            """Class.forName("net.neoforged.neoforge.common.NeoForge");""" to reflection,
            """java.lang.Class.forName("net.neoforged.bus.api.IEventBus", false, null);""" to reflection,
            """Class.forName(Calls.class.getModule(), "net.neoforged.fml.ModContainer");""" to reflection,
            """Class.forName(("net.neoforged.bus.api.IEventBus"));""" to reflection,
            """Class.forName((("net.neoforged.fml.ModContainer")));""" to reflection,
            """Class.forName(Calls.class.getModule(), ("net.neo" + ("forged.fml." + "ModContainer")));""" to reflection,
            """java.lang.Class.forName((Calls.CONTAINER), false, null);""" to reflection,
            """final String name = PREFIX + "bus.api.IEventBus"; Class.forName(name);""" to reflection,
            """Class.forName("net.neoforged." + player.toString());""" to reflection,
            """String SAFE = player.toString(); Class.forName(SAFE);""" to reflection,
            """Class.forName("[Lnet.neoforged.fml.ModContainer;");""" to reflection,
        ).withIndex()) {
            val project = loaderCallsProject("loader-call-$index", case.first)
            val before = snapshotProjectTree(project)
            val sdk = testSdk(itemStackMappings(), deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val result = NeoForgeToFabricMappingsPass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == case.second }, result.refusals.toString())
            if ("Calls.CONTAINER" in case.first || "final String name" in case.first) {
                assertTrue(result.refusals.any { it.reason.contains("'net.neoforged.") }, result.refusals.toString())
            }
            NeoForgeToFabricResourcePass(sdk).apply(project)
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    @Test
    fun preservesUnrelatedLookupsAndUserFoodMethods() {
        val project = loaderCallsProject("unrelated-calls", """
            this.getFoodProperties(player);
            Calls.forName("net.neoforged.example.Key");
            Calls.forName((CONTAINER));
            Calls.forName(player.toString());
            final String name = "java.lang." + ("Integer");
            Class.forName((name));
            Class.forName(Calls.SAFE);
            Class.forName("net.neoforgedtools.example.Plugin");
            Calls Class = this;
            Class.forName("net.neoforged.example.Key");
        """.trimIndent())
        val result = NeoForgeToFabricMappingsPass(testSdk(itemStackMappings())).apply(project)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val source = project.resolve("src/main/java/demo/Calls.java").readText()
        assertTrue("import net.minecraft.item.ItemStack;" in source)
        assertTrue("this.getFoodProperties(player)" in source)
        assertTrue("""Class.forName("net.neoforged.example.Key")""" in source)
        assertTrue("""Calls.forName("net.neoforged.example.Key")""" in source)
    }

    private fun languageProject(name: String, manifest: String, entries: String): Path {
        val root = tempDir.resolve(name)
        writeNeoForgeProject(root, emptyMap())
        val resources = root.resolve("src/main/resources")
        resources.resolve("pack.mcmeta").writeText(manifest)
        Files.createDirectories(resources.resolve("assets/demo_mod/lang")).resolve("en_us.json").writeText(entries)
        return root
    }

    @Test
    fun updatesOnlyTheFormatOfProvenLanguagePacks() {
        val entries = """{"demo_mod.key":"15 %s"}"""
        for ((index, fields) in listOf(
            """"description":"15 resources","pack_format":15""",
            """"pack_format":15, "description":"Demo 15"""",
        ).withIndex()) {
            val metadata = """{"pack":{$fields}}"""
            val project = languageProject("language-$index", metadata, entries)
            val before = snapshotProjectTree(project)
            val pass = NeoForgeToFabricResourcePass(testSdk())
            assertTrue("neo2fabric.res.language-pack-format" in pass.analyze(project).acceptedMatches)
            assertEquals(before, snapshotProjectTree(project))
            val result = pass.apply(project)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            assertEquals(metadata.replace(":15", ": 34"), project.resolve("src/main/resources/pack.mcmeta").readText())
            assertEquals(entries, project.resolve("src/main/resources/assets/demo_mod/lang/en_us.json").readText())
        }
    }

    @Test
    fun refusesAmbiguousLanguageMetadataAndNonStringTranslationsAtomically() {
        val metadata = """{"pack":{"description":"Demo","pack_format":15}}"""
        val entries = """{"key":"value"}"""
        val duplicate = languageProject("duplicate-pack", metadata, entries)
        Files.createDirectories(duplicate.resolve("src/generated/resources")).resolve("pack.mcmeta").writeText(metadata)
        for (project in listOf(
            duplicate,
            languageProject("range", metadata.replace("15}", """15,"supported_formats":[15,34]}"""), entries),
            languageProject("duplicate-key", metadata.replace("15}", """15,"pack_format":15}"""), entries),
            languageProject("nested", metadata, """{"key":{"text":"nested"}}"""),
            languageProject("overlay", metadata.replaceFirst("{", """{"overlays":{},"""), entries),
        )) {
            val before = snapshotProjectTree(project)
            val sdk = testSdk(deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val result = NeoForgeToFabricResourcePass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == "neo2fabric.res.refuse-language-pack" })
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    @Test
    fun leavesMixedPacksAndOtherFormatsAlone() {
        for ((index, other) in listOf("assets/demo_mod/models/item/a.json", "data/demo_mod/a.json",
            "assets/other/lang/en_us.json", null).withIndex()) {
            val metadata = """{"pack":{"description":"Demo","pack_format":${if (other == null) 34 else 15}}}"""
            val project = languageProject("unrelated-pack-$index", metadata, """{"key":"value"}""")
            if (other != null) {
                val extra = project.resolve("src/generated/resources/$other")
                Files.createDirectories(extra.parent)
                extra.writeText("{}")
            }
            val result = NeoForgeToFabricResourcePass(testSdk()).apply(project)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            assertFalse("neo2fabric.res.language-pack-format" in result.acceptedMatches)
            assertEquals(metadata, project.resolve("src/main/resources/pack.mcmeta").readText())
        }
    }

    private fun projectWithoutWrapper(name: String): Path {
        val root = tempDir.resolve(name)
        writeNeoForgeProject(root, emptyMap())
        Files.delete(root.resolve("gradle/wrapper/gradle-wrapper.properties"))
        Files.delete(root.resolve("gradle/wrapper"))
        Files.delete(root.resolve("gradle"))
        return root
    }

    @Test
    fun `stages missing target wrapper properties with the exact Loom distribution and checksum`() {
        val proj = projectWithoutWrapper("no-wrapper")
        val wrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties")
        val before = snapshotProjectTree(proj)
        val pass = NeoForgeToFabricGradleBuildPass(testSdk())
        assertTrue(pass.analyze(proj).refusals.isEmpty())
        assertEquals(before, snapshotProjectTree(proj))
        assertFalse(Files.exists(proj.resolve("gradle")))

        val result = pass.apply(proj)
        assertTrue(result.refusals.isEmpty())
        assertEquals(1, result.acceptedMatches.count { it == "neo2fabric.gradle.wrapper" })
        val properties = java.util.Properties()
        wrapper.toFile().reader().use { properties.load(it) }
        // Reviewed against the fabric@1.21.1 profile in component.json, independently of the emitter.
        val reviewed = "https://services.gradle.org/distributions/gradle-9.7.0-bin.zip" to
            "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
        assertEquals(reviewed, properties.getProperty("distributionUrl") to properties.getProperty("distributionSha256Sum"))
        assertEquals("true", properties.getProperty("validateDistributionUrl"))
        assertFalse(Files.exists(wrapper.resolveSibling("gradle-wrapper.jar")))
    }

    @Test
    fun `refuses conflicting wrapper paths before writing any target files`() {
        for ((i, path) in listOf("gradle", "gradle/wrapper", "gradle/wrapper/gradle-wrapper.properties").withIndex()) {
            val proj = projectWithoutWrapper("wrapper-conflict-$i")
            val target = proj.resolve(path)
            Files.createDirectories(target.parent)
            if (i == 2) Files.createDirectory(target) else target.writeText("owned")
            val before = snapshotProjectTree(proj)
            val result = NeoForgeToFabricGradleBuildPass(testSdk()).apply(proj)
            assertTrue(result.refusals.any { it.ruleId == "neo2fabric.gradle.unsupported-build" })
            assertEquals(before, snapshotProjectTree(proj))
        }
    }

    @Test
    fun `later refusal discards generated wrapper and does not create parent directories`() {
        val proj = projectWithoutWrapper("wrapper-rollback")
        val file = proj.resolve("src/main/java/demo/Demo.java")
        Files.createDirectories(file.parent)
        file.writeText("""
            package demo;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.bus.api.ICancellableEvent;
            @Mod("demo_mod") public class Demo implements ICancellableEvent {}
        """.trimIndent())
        val before = snapshotProjectTree(proj)
        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val result = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(result.refusals.any { it.ruleId == "neo2fabric.api.refuse-custom-event" })
        NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertEquals(before, snapshotProjectTree(proj))
        assertFalse(Files.exists(proj.resolve("gradle")))
    }

    @Test
    fun `converts ModDevGradle build, neoforge mods toml, @Mod entrypoint, DeferredRegister, and loader checks`() {
        val proj = tempDir.resolve("positive-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModList;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.loading.FMLEnvironment;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    import net.minecraft.world.item.Item;

                    @Mod("demo_mod")
                    public class DemoMod {
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("demo_mod");
                        public static final DeferredItem<Item> RUBY = ITEMS.register("ruby", () -> new Item(new Item.Properties()));

                        public DemoMod(IEventBus modEventBus) {
                            ITEMS.register(modEventBus);
                        }

                        public static boolean hasOtherMod() {
                            return ModList.get().isLoaded("other_mod") && FMLEnvironment.dist == Dist.CLIENT;
                        }

                        public static Item getRuby() {
                            return RUBY.get();
                        }
                    }
                """.trimIndent()
            )
        )

        val sdk = testSdk()
        val buildRes = NeoForgeToFabricGradleBuildPass(sdk).apply(proj)
        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        val buildTxt = proj.resolve("build.gradle").readText()
        assertTrue(buildTxt.contains("net.fabricmc.fabric-loom-remap"))
        assertTrue(buildTxt.contains("1.18.2"))
        assertTrue(buildTxt.contains("VERSION_21"))
        val wrapperTxt = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapperTxt.contains("gradle-9.7.0-bin.zip"))

        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val javaTxt = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertTrue(javaTxt.contains("implements ModInitializer"))
        assertTrue(javaTxt.contains("Registry.register(Registries.ITEM"))
        assertTrue(javaTxt.contains("Identifier.of(\"demo_mod\", \"ruby\")"))
        assertTrue(javaTxt.contains("FabricLoader.getInstance().isModLoaded(\"other_mod\")"))
        assertTrue(javaTxt.contains("FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT"))
        assertTrue(javaTxt.contains("return RUBY;"))
        assertFalse(javaTxt.contains("net.neoforged."))

        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")
        assertFalse(proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").isRegularFile())
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"id\": \"demo_mod\""))
        assertTrue(fmj.contains("\"com.example.demo.DemoMod\""))
        assertTrue(fmj.contains("\"license\": \"MIT\""))
    }

    @Test
    fun `explicitly refuses NeoForge capabilities, attachments, event priority, coremods, and NeoForge mixins`() {
        val sdk = testSdk()

        val capProj = tempDir.resolve("cap-mod")
        writeNeoForgeProject(
            capProj,
            mapOf(
                "com/example/demo/CapMod.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
                    public class CapMod {
                        public static void onCaps(RegisterCapabilitiesEvent event) {}
                    }
                """.trimIndent()
            )
        )
        val capRes = NeoForgeToFabricApiPass(sdk).apply(capProj)
        assertTrue(capRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-capabilities" })

        val attProj = tempDir.resolve("att-mod")
        writeNeoForgeProject(
            attProj,
            mapOf(
                "com/example/demo/AttMod.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.attachment.AttachmentType;
                    public class AttMod {
                        public AttachmentType<Integer> counter;
                    }
                """.trimIndent()
            )
        )
        val attRes = NeoForgeToFabricApiPass(sdk).apply(attProj)
        assertTrue(attRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-attachments" })

        val prioProj = tempDir.resolve("prio-mod")
        writeNeoForgeProject(
            prioProj,
            mapOf(
                "com/example/demo/PrioMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.EventPriority;
                    import net.neoforged.bus.api.SubscribeEvent;
                    public class PrioMod {
                        @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
                        public void onEvent(Object e) {}
                    }
                """.trimIndent()
            )
        )
        val prioRes = NeoForgeToFabricApiPass(sdk).apply(prioProj)
        assertTrue(prioRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-eventbus-priority" })

        val coreProj = tempDir.resolve("core-mod")
        writeNeoForgeProject(coreProj, emptyMap(), coremodsJson = "{\"demo\": \"demo.js\"}")
        val coreRes = NeoForgeToFabricGradleBuildPass(sdk).apply(coreProj)
        assertTrue(coreRes.refusals.any { it.ruleId == "neo2fabric.gradle.unsupported-build" })

        val mixinProj = tempDir.resolve("neo-mixin-mod")
        writeNeoForgeProject(
            mixinProj,
            mapOf(
                "com/example/demo/BadMixin.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.common.NeoForge;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(NeoForge.class)
                    public class BadMixin {}
                """.trimIndent()
            )
        )
        val mixinRes = NeoForgeToFabricApiPass(sdk).apply(mixinProj)
        assertTrue(mixinRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-neoforge-mixin" })
    }

    @Test
    fun `joins Mojang ProGuard, Intermediary Tiny v2, and Yarn Tiny v2 and maps AT entries losslessly or refuses`() {
        val mojangProguard = """
            # compiler: R8
            net.minecraft.resources.ResourceLocation -> akv:
                java.lang.String namespace -> a
                java.lang.String getPath() -> b
            net.minecraft.world.item.Item -> cul:
                int maxStackSize -> c
                boolean isComplex() -> d
        """.trimIndent()
        val intermediaryTiny = """
            tiny	2	0	official	intermediary
            c	akv	net/minecraft/class_2960
            	f	Ljava/lang/String;	a	field_13353
            	m	()Ljava/lang/String;	b	method_12832
            c	cul	net/minecraft/class_1792
            	f	I	c	field_8012
            	m	()Z	d	method_7886
        """.trimIndent()
        val yarnTiny = """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2960	net/minecraft/util/Identifier
            	f	Ljava/lang/String;	field_13353	namespace
            	m	()Ljava/lang/String;	method_12832	getPath
            c	net/minecraft/class_1792	net/minecraft/item/Item
            	f	I	field_8012	maxCount
            	m	()Z	method_7886	isNetworkSynced
        """.trimIndent()

        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(mojangProguard, intermediaryTiny, yarnTiny)
        assertEquals("net.minecraft.util.Identifier", table.mapClass("net.minecraft.resources.ResourceLocation"))
        assertEquals("net.minecraft.item.Item", table.mapClass("net.minecraft.world.item.Item"))
        assertEquals("Lnet/minecraft/util/Identifier;", table.mapDescriptor("Lnet/minecraft/resources/ResourceLocation;"))

        val mappedMethod = table.resolveUniqueMethod("net.minecraft.world.item.Item", "isComplex", 0)
        assertNotNull(mappedMethod)
        assertEquals("isNetworkSynced", mappedMethod.yarnName)

        val mappedField = table.resolveUniqueField("net.minecraft.world.item.Item", "maxStackSize")
        assertNotNull(mappedField)
        assertEquals("maxCount", mappedField.yarnName)
        assertEquals("I", mappedField.yarnDesc)

        val resPass = NeoForgeToFabricResourcePass(testSdk())
        assertEquals(
            "accessible\tclass\tnet/minecraft/item/Item",
            resPass.convertAccessTransformerLine("public net.minecraft.world.item.Item", table)
        )
        assertEquals(
            "accessible\tfield\tnet/minecraft/item/Item\tmaxCount\tI\nmutable\tfield\tnet/minecraft/item/Item\tmaxCount\tI",
            resPass.convertAccessTransformerLine("public-f net.minecraft.world.item.Item maxStackSize", table)
        )
        assertEquals(
            "accessible\tmethod\tnet/minecraft/item/Item\tisNetworkSynced\t()Z",
            resPass.convertAccessTransformerLine("public net.minecraft.world.item.Item isComplex()Z", table)
        )
        // Refuses +f, protected, and unmapped class
        assertNull(resPass.convertAccessTransformerLine("public+f net.minecraft.world.item.Item maxStackSize", table))
        assertNull(resPass.convertAccessTransformerLine("protected net.minecraft.world.item.Item", table))
        assertNull(resPass.convertAccessTransformerLine("public net.minecraft.world.UnknownClass", table))
    }

    private val validAt = "public net.minecraft.world.item.ItemStack\n"

    private fun transformerProject(name: String, vararg files: String): Path {
        val project = tempDir.resolve(name)
        val declarations = files.joinToString("\n") { "[[accessTransformers]]\nfile=\"$it\"" }
        writeNeoForgeProject(project, emptyMap(), declarations, validAt)
        return project
    }

    private fun assertAtRefused(project: Path) {
        val before = snapshotProjectTree(project)
        val sdk = testSdk(itemStackMappings(), deferFlushToFinalPass = true)
        val gradle = NeoForgeToFabricGradleBuildPass(sdk).apply(project)
        assertTrue(gradle.refusals.any { it.ruleId == "neo2fabric.gradle.unsupported-build" }, project.toString())
        val result = NeoForgeToFabricResourcePass(sdk).apply(project)
        assertTrue(result.refusals.any { it.ruleId == "neo2fabric.res.refuse-access-transformer" }, project.toString())
        assertEquals(before, snapshotProjectTree(project))
    }

    @Test
    fun refusesOutsideRootAndCommentsOnlyTransformerEscapes() {
        val outside = tempDir.resolve("outside.cfg")
        for ((index, content) in listOf(validAt, "# comments only\n").withIndex()) {
            outside.writeText(content)
            assertAtRefused(transformerProject("escape-$index", "../../../../outside.cfg"))
            assertAtRefused(transformerProject("absolute-$index", outside.toString().replace('\\', '/')))
            assertEquals(content, outside.readText())
        }
        val project = transformerProject("project-escape", "../private.cfg")
        project.resolve("src/main/private.cfg").writeText(validAt)
        assertAtRefused(project)
    }

    @Test
    fun refusesAliasedMissingAndAmbiguousTransformers() {
        val standard = "META-INF/accesstransformer.cfg"
        for ((i, name) in listOf("./$standard", "META-INF/../$standard", "META-INF//accesstransformer.cfg",
            "META-INF\\accesstransformer.cfg", "missing.cfg").withIndex()) {
            assertAtRefused(transformerProject("alias-$i", name))
        }
        assertAtRefused(transformerProject("duplicate", standard, standard))
        val ambiguous = transformerProject("ambiguous", standard)
        val other = ambiguous.resolve("src/generated/resources/$standard")
        Files.createDirectories(other.parent)
        other.writeText(validAt)
        assertAtRefused(ambiguous)
        val outside = tempDir.resolve("other")
        Files.createDirectory(outside)
        outside.resolve("rules.cfg").writeText(validAt)
        val linked = transformerProject("symlink", "link.cfg")
        Files.createSymbolicLink(linked.resolve("src/main/resources/link.cfg"), outside.resolve("rules.cfg"))
        assertAtRefused(linked)
        val ancestor = transformerProject("ancestor", "links/rules.cfg")
        Files.createSymbolicLink(ancestor.resolve("src/main/resources/links"), outside)
        assertAtRefused(ancestor)
        val hard = transformerProject("hardlink", "hard.cfg")
        Files.createLink(hard.resolve("src/main/resources/hard.cfg"), hard.resolve("src/main/resources/$standard"))
        assertAtRefused(hard)
        assertEquals(validAt, outside.resolve("rules.cfg").readText())
    }

    @Test
    fun preservesOwnedCommentsOnlyTransformerAlongsideConvertedInput() {
        val project = transformerProject("owned", "notes.cfg", "META-INF/accesstransformer.cfg")
        val resources = project.resolve("src/main/resources")
        val notes = resources.resolve("notes.cfg")
        notes.writeText("# documentation\r\n")
        val result = NeoForgeToFabricResourcePass(testSdk(itemStackMappings())).apply(project)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals("# documentation\r\n", notes.readText())
        assertFalse(Files.exists(resources.resolve("META-INF/accesstransformer.cfg")))
        assertTrue(resources.resolve("demo_mod.accesswidener").readText().contains("net/minecraft/item/ItemStack"))
    }

    @Test
    fun refusesTransformerOrDeclarationChangedBetweenPasses() {
        for (changeDeclaration in listOf(false, true)) {
            val root = transformerProject("changed-between-$changeDeclaration", "META-INF/accesstransformer.cfg")
            val sdk = testSdk(itemStackMappings(), deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(root).refusals.isEmpty())
            val meta = root.resolve("src/main/resources/META-INF")
            val changed = meta.resolve(if (changeDeclaration) "neoforge.mods.toml" else "accesstransformer.cfg")
            changed.writeText(changed.readText() + "# concurrent change\n")
            val before = snapshotProjectTree(root)
            val result = NeoForgeToFabricResourcePass(sdk).apply(root)
            assertTrue(result.refusals.any { it.ruleId == "neo2fabric.res.refuse-access-transformer" })
            assertEquals(before, snapshotProjectTree(root))
        }
    }

    private fun fileKey(path: Path) = PhysicalFileIdentity.requireRegularFile(path).key

    @Test
    fun committedPublicationReportsBackupAndScratchCleanupFailures() {
        val root = Files.createDirectory(tempDir.resolve("cleanup"))
        val a = root.resolve("a").apply { writeText("old a") }
        val b = root.resolve("b").apply { writeText("old b") }
        val visited = mutableListOf<String>()
        val warnings = publishProject(root, listOf(a, b).associateWith { OriginalFile.capture(root, it) },
            mapOf(a to "committed", b to "also committed"), emptySet(), beforePublish = {}, cleanup = { path ->
                visited.add(path.fileName.toString())
                if (path.fileName.toString() == "old-0") throw IOException("private detail: $path")
                Files.delete(path)
            })
        assertEquals("committed", a.readText())
        assertEquals("also committed", b.readText())
        assertEquals(3, visited.size)
        assertEquals(2, warnings.size)
        assertTrue(warnings.any { "backup" in it.text })
        assertTrue(warnings.any { "scratch" in it.text })
        assertTrue(warnings.all { "committed" in it.text && root.toString() !in it.text })
    }

    private fun checkPublicationRollback(failAt: Int) {
        val root = Files.createDirectory(tempDir.resolve("rollback-$failAt"))
        val targets = listOf("one", "generated/nested/two", "three", "four").map { root.resolve(it) }
        val originals = targets.filterIndexed { i, _ -> i != 1 }
        originals.forEach { it.writeText("original ${it.fileName}") }
        val before = snapshotProjectTree(root)
        val keys = originals.associateWith(::fileKey)
        val sdk = testSdk(deferFlushToFinalPass = true)
        sdk.stageWrite(root, targets[0], "first edit")
        sdk.stageWrite(root, targets[0], "replacement")
        sdk.stageWrite(root, targets[1], "new file")
        sdk.stageDelete(root, targets[2])
        sdk.stageDelete(root, targets[3])
        val visited = mutableListOf<Path>()
        assertFailsWith<IOException> {
            sdk.flushStagedToDisk(root) { target ->
                visited.add(target)
                if (target == targets[failAt]) {
                    assertEquals("replacement", targets[0].readText())
                    if (failAt == 3) {
                        assertEquals("new file", targets[1].readText())
                        assertFalse(Files.exists(targets[2]))
                    }
                    throw IOException("injected publication failure")
                }
            }
        }
        assertEquals(targets.take(failAt + 1), visited)
        assertEquals(before, snapshotProjectTree(root))
        assertEquals(keys, originals.associateWith(::fileKey))
        assertEquals(originals.toSet(), Files.list(root).use { it.toList().toSet() })
        assertEquals("replacement", sdk.readEffectiveText(root, targets[0]))
        assertFalse(sdk.effectiveFileExists(root, targets[3]))
        sdk.flushStagedToDisk(root)
        assertEquals(mapOf("one" to "replacement", "generated/nested/two" to "new file"), snapshotProjectTree(root))
    }

    @Test
    fun rollsBackSecondWriteFailure() = checkPublicationRollback(1)

    @Test
    fun rollsBackFinalDeleteFailure() = checkPublicationRollback(3)

    @Test
    fun afterEffectFailuresRestoreOriginalEntriesAndDirectories() {
        for (effect in PublishEffect.values()) {
            val root = Files.createDirectory(tempDir.resolve(effect.name))
            val file = root.resolve("existing").apply { writeText("old") }
            val other = root.resolve("new/sub/file")
            val key = fileKey(file)
            val pins = listOf(file, other).associateWith { OriginalFile.capture(root, it) }
            assertFailsWith<IOException> {
                publishProject(root, pins, mapOf(file to "new", other to "other"), emptySet(), {},
                    afterEffect = { step, _ -> if (step == effect) throw IOException("after $effect") })
            }
            assertEquals(key, fileKey(file))
            assertEquals("old", file.readText())
            assertEquals(listOf(file), Files.list(root).use { it.toList() })
        }
    }

    @Test
    fun substitutedScratchAndPreparedEntriesCannotBeInstalledOrRetired() {
        for (mode in listOf("scratch", "prepared", "bytes")) {
            val root = Files.createDirectory(tempDir.resolve(mode))
            val file = root.resolve("file").apply { writeText("old") }
            lateinit var foreign: Path
            assertFailsWith<Exception> {
                publishProject(root, mapOf(file to OriginalFile.capture(root, file)), mapOf(file to "planned"),
                    emptySet(), beforePublish = {
                        val scratch = Files.list(root).use { it.filter { dir -> Files.isDirectory(dir) }.toList().single() }
                        foreign = scratch.resolve("new-0")
                        if (mode == "scratch") {
                            Files.move(scratch, root.resolve("saved"))
                            Files.createDirectory(scratch)
                        } else if (mode == "prepared") Files.move(foreign, root.resolve("saved"))
                        foreign.writeText(if (mode == "prepared") "planned" else "foreign")
                    })
            }
            assertEquals("old", file.readText())
            assertEquals(if (mode == "prepared") "planned" else "foreign", foreign.readText())
        }
    }

    @Test
    fun backupAndCreatedDirectoryReplacementBlockDestructiveRollback() {
        for (effect in listOf(PublishEffect.BACKUP, PublishEffect.DIRECTORY)) {
            val root = Files.createTempDirectory(tempDir, "recovery-")
            val file = if (effect == PublishEffect.BACKUP) root.resolve("file").apply { writeText("old") }
                else root.resolve("new/file")
            lateinit var foreign: Path
            val failure = assertFailsWith<IOException> {
                publishProject(root, mapOf(file to OriginalFile.capture(root, file)), mapOf(file to "planned"),
                    emptySet(), {}, afterEffect = { step, path ->
                        if (step == effect) {
                            Files.move(path, root.resolve("saved"))
                            foreign = path
                            if (step == PublishEffect.BACKUP) path.writeText("different") else Files.createDirectory(path)
                            throw IOException("injected")
                        }
                    })
            }
            assertTrue(failure.suppressed.isNotEmpty())
            if (effect == PublishEffect.BACKUP) {
                assertEquals("different", foreign.readText())
                assertEquals("old", root.resolve("saved").readText())
                assertFalse(Files.exists(file))
            } else assertTrue(Files.isDirectory(foreign))
        }
    }

    @Test
    fun changesBetweenInspectionAndStagingInvalidateThePlan() {
        for (name in listOf("build.gradle", "gradle.properties", "src/main/resources/META-INF/neoforge.mods.toml")) {
            val root = Files.createTempDirectory(tempDir, "snapshot-")
            writeNeoForgeProject(root, emptyMap())
            val sdk = testSdk()
            val info = sdk.inspectSource(root)
            val file = root.resolve(name)
            assertTrue(file.isRegularFile())
            val source = file.readText()
            file.writeText("concurrent")
            assertEquals(source, sdk.readEffectiveText(root, file))
            assertEquals(info.properties, sdk.inspectSource(root).properties)
            sdk.stageWrite(root, file, "stale")
            assertFailsWith<IllegalStateException> { sdk.flushStagedToDisk(root) }
            assertEquals("concurrent", file.readText())
        }
    }

    @Test
    fun intermediatePublicationRetainsMetadataIdentityAndBytesUntilResourcesFinish() {
        for (edit in listOf("toml", "identity", "properties", "unchanged")) {
            val root = tempDir.resolve("immediate-$edit")
            writeNeoForgeProject(root, emptyMap())
            val sdk = testSdk(deferFlushToFinalPass = false)
            val build = NeoForgeToFabricGradleBuildPass(sdk).apply(root)
            assertTrue(build.refusals.isEmpty(), build.refusals.toString())
            val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml")
            val props = root.resolve("gradle.properties")
            val output = root.resolve("src/main/resources/fabric.mod.json")
            assertTrue("yarn_mappings=" in props.readText())
            when (edit) {
                "toml" -> toml.writeText(toml.readText().replace("Demo Mod", "External Name"))
                "identity" -> {
                    val saved = Files.move(toml, root.resolve("saved.toml"))
                    Files.copy(saved, toml)
                }
                "properties" -> props.writeText(props.readText().replace("1.2.3", "9.8.7"))
            }
            val resources = NeoForgeToFabricResourcePass(sdk)
            if (edit == "unchanged") {
                val result = resources.apply(root)
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                assertEquals("Demo Mod", Json.parseToJsonElement(output.readText()).jsonObject.getValue("name").jsonPrimitive.content)
            } else {
                val before = snapshotProjectTree(root)
                val refused = resources.apply(root)
                assertTrue(refused.refusals.any { "Source metadata changed" in it.reason }, edit)
                assertTrue(refused.changes.isEmpty())
                assertEquals(before, snapshotProjectTree(root))
                assertFalse(Files.exists(output))
            }
            assertNull(sdk.cachedModsToml(root))
            assertNull(sdk.cachedProperties(root))
        }
    }

    @Test
    fun finalAnalysisAndVetoClearOnlyTheCompletedProjectsDerivedState() {
        val root = tempDir.resolve("reuse")
        val other = tempDir.resolve("independent")
        writeNeoForgeProject(root, emptyMap())
        val sdk = testSdk(deferFlushToFinalPass = true)
        val build = NeoForgeToFabricGradleBuildPass(sdk)
        val resources = NeoForgeToFabricResourcePass(sdk)
        sdk.addMainEntrypoint(other, "demo.Independent")
        assertTrue(build.analyze(root).refusals.isEmpty())
        assertNotNull(sdk.cachedModsToml(root))
        sdk.addMainEntrypoint(root, "demo.Old")
        sdk.addClientEntrypoint(root, "demo.Client")
        sdk.addServerEntrypoint(root, "demo.Server")
        sdk.addGameTestEntrypoint(root, "demo.Tests")
        assertTrue(resources.analyze(root).refusals.isEmpty())
        assertFalse(sdk.isMigratedProject(root))
        assertNull(sdk.cachedProperties(root))
        assertNull(sdk.cachedModsToml(root))
        assertFalse(sdk.hadSourceModsTomlFile(root))
        assertTrue(sdk.mainEntrypoints(root).isEmpty() && sdk.clientEntrypoints(root).isEmpty())
        assertTrue(sdk.serverEntrypoints(root).isEmpty() && sdk.gameTestEntrypoints(root).isEmpty())
        sdk.setAccessWidener(root, "old.accesswidener")
        sdk.addAutoAccessWidenerEntry(root, "accessible\tclass\tdemo/Old")
        sdk.markRefusal(root)
        assertTrue(sdk.hasPriorRefusal(root))
        resources.apply(root)
        val output = root.resolve("src/main/resources/fabric.mod.json")
        assertFalse(Files.exists(output))
        assertFalse(sdk.hasPriorRefusal(root))
        assertNull(sdk.accessWidener(root))
        assertTrue(sdk.autoAccessWidenerEntries(root).isEmpty())
        assertEquals(setOf("demo.Independent"), sdk.mainEntrypoints(other))

        val props = root.resolve("gradle.properties")
        props.writeText(props.readText().replace("1.2.3", "2.3.4"))
        val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        toml.writeText(toml.readText().replace("Demo Mod", "Updated Name"))
        assertTrue(build.apply(root).refusals.isEmpty())
        val result = resources.apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val metadata = Json.parseToJsonElement(output.readText()).jsonObject
        assertEquals("Updated Name", metadata.getValue("name").jsonPrimitive.content)
        assertEquals("2.3.4", metadata.getValue("version").jsonPrimitive.content)
        assertFalse("entrypoints" in metadata || "accessWidener" in metadata)
        assertNull(sdk.cachedProperties(root))
    }

    @Test
    fun loomBindingUsesOneTopLevelBlockAndRechecksTheAssignment() {
        val name = "demo.accesswidener"
        val decoy = "def text = 'loom { accessWidenerPath }'\r\n// loom {\r\n"
        val output = bindLoomWidener(decoy + "loom /* owner */ {\r\n}\r\n", name)
        assertTrue(output.startsWith(decoy))
        assertTrue("accessWidenerPath = file(\"src/main/resources/$name\")" in output)
        assertEquals(output, bindLoomWidener(output, name))
        assertTrue("loom {" in bindLoomWidener("plugins {}", name))
        for (bad in listOf("loom {", "loom {}\nloom {}", "other { loom {} }",
            "loom { accessWidenerPath = file('different') }", "other { accessWidenerPath = file('x') }")) {
            assertFailsWith<IllegalArgumentException> { bindLoomWidener(bad, name) }
        }
        assertFalse(NeoForgeToFabricProjectLayout.usesHostEnvironment("def environmentVariable = 'fixed'"))
        assertTrue(NeoForgeToFabricProjectLayout.usesHostEnvironment("providers.environmentVariable('PATH')"))
    }

    @Test
    fun rechecksFullPlanBeforePublishingFirstWrite() {
        val root = Files.createDirectory(tempDir.resolve("changed-input"))
        val first = root.resolve("first")
        val last = root.resolve("last")
        last.writeText("source")
        val sdk = testSdk()
        sdk.stageWrite(root, first, "new")
        sdk.stageWrite(root, last, "replace")
        last.writeText("concurrent edit")
        sdk.stageWrite(root, last, "replace again")
        assertFailsWith<IllegalStateException> {
            sdk.flushStagedToDisk(root) { throw AssertionError("started publishing a stale plan") }
        }
        assertEquals(mapOf("last" to "concurrent edit"), snapshotProjectTree(root))
    }

    @Test
    fun rechecksTransformerIdentityAndBytesAtDeletion() {
        for (replace in listOf(true, false)) {
            val root = transformerProject("changed-at-$replace")
            val at = root.resolve("src/main/resources/META-INF/accesstransformer.cfg")
            val input = NeoForgeToFabricProjectLayout.inspect(root).accessTransformers(null).single()
            val sdk = testSdk()
            sdk.rememberOriginal(root, input)
            val generated = root.resolve("out")
            sdk.stageWrite(root, generated, "generated")
            sdk.stageDelete(root, at)
            assertFailsWith<IllegalStateException> {
                sdk.flushStagedToDisk(root) { target ->
                    if (target == at) {
                        assertTrue(Files.exists(generated))
                        if (replace) Files.move(at, root.resolve("saved-original"))
                        at.writeText(if (replace) validAt else "# new bytes\n")
                    }
                }
            }
            assertEquals(if (replace) validAt else "# new bytes\n", at.readText())
            assertFalse(Files.exists(generated))
        }
    }

    @Test
    fun `refuses wildcard access transformers and preserves unrelated user symbols during mapping`() {
        val proj = tempDir.resolve("wildcard-at")
        writeNeoForgeProject(proj, emptyMap(), accessTransformer = "public net.minecraft.world.item.Item *\n")
        val resPass = NeoForgeToFabricResourcePass(testSdk())
        val result = resPass.apply(proj)
        assertTrue(result.refusals.any { it.ruleId == "neo2fabric.res.refuse-access-transformer" })
        assertFalse(proj.resolve("src/main/resources/demo_mod.accesswidener").isRegularFile())
    }

    @Test
    fun `maps nested Mojang types such as Item Properties to Yarn Item Settings`() {
        val mojangProguard = """
            net.minecraft.world.item.Item -> cul:
                int maxStackSize -> c
            net.minecraft.world.item.Item${'$'}Properties -> cul${'$'}a:
                int maxStackSize -> a
            net.minecraft.world.level.block.state.BlockBehaviour -> dtb:
            net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties -> dtb${'$'}d:
        """.trimIndent()
        val intermediaryTiny = """
            tiny	2	0	official	intermediary
            c	cul	net/minecraft/class_1792
            c	cul${'$'}a	net/minecraft/class_1792${'$'}class_1793
            c	dtb	net/minecraft/class_4970
            c	dtb${'$'}d	net/minecraft/class_4970${'$'}class_2251
        """.trimIndent()
        val yarnTiny = """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1792	net/minecraft/item/Item
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            c	net/minecraft/class_4970	net/minecraft/block/AbstractBlock
            c	net/minecraft/class_4970${'$'}class_2251	net/minecraft/block/AbstractBlock${'$'}Settings
        """.trimIndent()
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(mojangProguard, intermediaryTiny, yarnTiny)
        assertEquals(
            "net.minecraft.item.Item.Settings",
            table.mapClass("net.minecraft.world.item.Item.Properties")
        )
        assertEquals(
            "net.minecraft.block.AbstractBlock.Settings",
            table.mapClass("net.minecraft.world.level.block.state.BlockBehaviour.Properties")
        )

        // End-to-end AST test: nested constructor, static nested receiver, and shadowed class preservation
        val proj = tempDir.resolve("nested-ast-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/NestedDemo.java" to """
                    package com.example.demo;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.level.block.state.BlockBehaviour;

                    public class NestedDemo {
                        public Object mkItem() {
                            return new Item.Properties();
                        }
                        public Object mkBlockSettings() {
                            return BlockBehaviour.Properties.of();
                        }
                    }
                """.trimIndent(),
                "com/example/demo/Item.java" to """
                    package com.example.demo;
                    public class Item {
                        public static class Properties {}
                        public Object keepLocal() {
                            return new Item.Properties();
                        }
                    }
                """.trimIndent(),
            )
        )
        val tableWithOf = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.item.Item -> cul:
            net.minecraft.world.item.Item${'$'}Properties -> cul${'$'}a:
            net.minecraft.world.level.block.state.BlockBehaviour -> dtb:
            net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties -> dtb${'$'}d:
                net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties of() -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	cul	net/minecraft/class_1792
            c	cul${'$'}a	net/minecraft/class_1792${'$'}class_1793
            c	dtb	net/minecraft/class_4970
            c	dtb${'$'}d	net/minecraft/class_4970${'$'}class_2251
            	m	()Ldtb${'$'}d;	a	method_9637
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1792	net/minecraft/item/Item
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            c	net/minecraft/class_4970	net/minecraft/block/AbstractBlock
            c	net/minecraft/class_4970${'$'}class_2251	net/minecraft/block/AbstractBlock${'$'}Settings
            	m	()Lnet/minecraft/class_4970${'$'}class_2251;	method_9637	create
            """.trimIndent(),
        )
        val sdkWithTable = testSdk(tableWithOf)
        val mapRes = NeoForgeToFabricMappingsPass(sdkWithTable).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected refusals: ${mapRes.refusals}")
        val demoTxt = proj.resolve("src/main/java/com/example/demo/NestedDemo.java").readText()
        assertTrue(demoTxt.contains("import net.minecraft.item.Item;"), demoTxt)
        assertTrue(demoTxt.contains("import net.minecraft.block.AbstractBlock;"), demoTxt)
        assertTrue(demoTxt.contains("new Item.Settings()"), demoTxt)
        assertTrue(demoTxt.contains("AbstractBlock.Settings.create()"), demoTxt)
        val localItemTxt = proj.resolve("src/main/java/com/example/demo/Item.java").readText()
        assertTrue(localItemTxt.contains("new Item.Properties()"), localItemTxt)
    }

    @Test
    fun `converts cross-file DeferredRegister helper, templates neoforge mods toml, and RegisterCommandsEvent`() {
        val proj = tempDir.resolve("cross-file-mod")
        val templatesMeta = proj.resolve("src/main/templates/META-INF")
        Files.createDirectories(templatesMeta)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            "mod_id=helper_mod\nmod_version=2.0.0\nmod_group_id=com.example.helper\nneo_version=21.1.230\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge { version = project.neo_version }\n"
        )
        templatesMeta.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="helper_mod"
            version="${'$'}{mod_version}"
            displayName="Helper Mod"
            """.trimIndent() + "\n"
        )
        val pkg = proj.resolve("src/main/java/com/example/helper")
        Files.createDirectories(pkg)
        pkg.resolve("ModItems.java").writeText(
            """
            package com.example.helper;
            import net.minecraft.item.Item;
            import net.neoforged.neoforge.registries.DeferredItem;
            import net.neoforged.neoforge.registries.DeferredRegister;

            public class ModItems {
                public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("helper_mod");
                public static final DeferredItem<Item> SAPPHIRE = ITEMS.registerSimpleItem("sapphire");
            }
            """.trimIndent()
        )
        pkg.resolve("HelperMod.java").writeText(
            """
            package com.example.helper;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.RegisterCommandsEvent;

            @Mod("helper_mod")
            public class HelperMod {
                public HelperMod(IEventBus modEventBus) {
                    ModItems.ITEMS.register(modEventBus);
                    NeoForge.EVENT_BUS.register(this);
                }

                @SubscribeEvent
                public void onRegisterCommands(RegisterCommandsEvent event) {
                    var dispatcher = event.getDispatcher();
                    var registryAccess = event.getBuildContext();
                    var environment = event.getCommandSelection();
                    var item = ModItems.SAPPHIRE.get();
                }
            }
            """.trimIndent()
        )

        val sdk = testSdk()
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val itemsTxt = pkg.resolve("ModItems.java").readText()
        assertTrue(itemsTxt.contains("Registry.register(Registries.ITEM, Identifier.of(\"helper_mod\", \"sapphire\"), new Item(new Item.Settings()))"))
        assertTrue(itemsTxt.contains("public static void register()"))

        val modTxt = pkg.resolve("HelperMod.java").readText()
        assertTrue(modTxt.contains("ModItems.register();"))
        assertTrue(modTxt.contains("CommandRegistrationCallback.EVENT.register("))
        assertTrue(modTxt.contains("CommandDispatcher<ServerCommandSource> _mpDispatcher"))
        assertTrue(modTxt.contains("var dispatcher = _mpDispatcher;"))
        assertTrue(modTxt.contains("var registryAccess = _mpRegistryAccess;"))
        assertTrue(modTxt.contains("var environment = _mpEnvironment;"))
        assertTrue(modTxt.contains("var item = ModItems.SAPPHIRE;"))
        assertFalse(modTxt.contains("event.getDispatcher()"))

        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")
        assertTrue(proj.resolve("src/main/resources/fabric.mod.json").isRegularFile())
        assertFalse(templatesMeta.resolve("neoforge.mods.toml").isRegularFile())
    }

    @Test
    fun `explicitly refuses unmapped event and unsupported event member calls`() {
        val proj = tempDir.resolve("bad-event-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/BadEventMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

                    @Mod("demo_mod")
                    public class BadEventMod {
                        public BadEventMod(IEventBus bus) {
                            NeoForge.EVENT_BUS.register(this);
                        }

                        @SubscribeEvent
                        public void onTooltip(ItemTooltipEvent event) {
                            Object player = event.getEntity();
                        }
                    }
                """.trimIndent()
            )
        )
        val sdk = testSdk()
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" })
    }

    @Test
    fun `maps Mixin @At target, @Slice, @Mixin targets, @Accessor, @Shadow, and unchanged-name field AT`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.item.Item -> cul:
            net.minecraft.world.item.Item${'$'}Properties -> cul${'$'}a:
                net.minecraft.world.item.Item${'$'}Properties stacksTo(int) -> a
            net.minecraft.world.item.Items -> cun:
            net.minecraft.world.item.PotionItem -> cvr:
            net.minecraft.world.level.block.state.BlockBehaviour -> dtb:
                boolean isRandomlyTicking -> aC
            net.minecraft.world.level.block.state.properties.IntegerProperty -> duf:
                int max -> c
            net.minecraft.server.network.ServerLoginPacketListenerImpl -> arq:
                java.lang.String authenticatedProfile -> h
                void startClientVerification(java.lang.String) -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	cul	net/minecraft/class_1792
            c	cul${'$'}a	net/minecraft/class_1792${'$'}class_1793
            	m	(I)Lcul${'$'}a;	a	method_7889
            c	cun	net/minecraft/class_1802
            c	cvr	net/minecraft/class_1812
            c	dtb	net/minecraft/class_4970
            	f	Z	aC	field_23163
            c	duf	net/minecraft/class_2758
            	f	I	c	field_12611
            c	arq	net/minecraft/class_3248
            	f	Ljava/lang/String;	h	field_14160
            	m	(Ljava/lang/String;)V	a	method_14380
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1792	net/minecraft/item/Item
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            	m	(I)Lnet/minecraft/class_1792${'$'}class_1793;	method_7889	maxCount
            c	net/minecraft/class_1802	net/minecraft/item/Items
            c	net/minecraft/class_1812	net/minecraft/item/PotionItem
            c	net/minecraft/class_4970	net/minecraft/block/AbstractBlock
            	f	Z	field_23163	randomTicks
            c	net/minecraft/class_2758	net/minecraft/state/property/IntProperty
            	f	I	field_12611	max
            c	net/minecraft/class_3248	net/minecraft/server/network/ServerLoginNetworkHandler
            	f	Ljava/lang/String;	field_14160	profile
            	m	(Ljava/lang/String;)V	method_14380	startVerify
            """.trimIndent(),
        )
        assertEquals(
            "Lnet/minecraft/item/Item\$Settings;maxCount(I)Lnet/minecraft/item/Item\$Settings;",
            table.mapMixinMemberTarget("Lnet/minecraft/world/item/Item\$Properties;stacksTo(I)Lnet/minecraft/world/item/Item\$Properties;")
        )
        assertEquals(
            "Lnet/minecraft/item/PotionItem;",
            table.mapMixinMemberTarget("Lnet/minecraft/world/item/PotionItem;")
        )
        // Unchanged field name (`max` -> `max`) still resolves descriptor `I` for Access Widener!
        val resPass = NeoForgeToFabricResourcePass(testSdk(table))
        assertEquals(
            "accessible\tfield\tnet/minecraft/state/property/IntProperty\tmax\tI",
            resPass.convertAccessTransformerLine("public net.minecraft.world.level.block.state.properties.IntegerProperty max", table)
        )

        val proj = tempDir.resolve("mixin-ast-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/MyAccessor.java" to """
                    package com.example.demo;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(BlockBehaviour.class)
                    public interface MyAccessor {
                        @Accessor("isRandomlyTicking")
                        void setTicking(boolean v);
                    }
                """.trimIndent(),
                "com/example/demo/LoginMixin.java" to """
                    package com.example.demo;
                    import net.minecraft.server.network.ServerLoginPacketListenerImpl;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(ServerLoginPacketListenerImpl.class)
                    public class LoginMixin {
                        @Shadow private String authenticatedProfile;
                        @Shadow void startClientVerification(String p) {}
                        void helper(String p) {
                            authenticatedProfile = p;
                            startClientVerification(authenticatedProfile);
                        }
                    }
                """.trimIndent(),
            )
        )
        val mapRes = NeoForgeToFabricMappingsPass(testSdk(table)).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected refusals: ${mapRes.refusals}")
        val accTxt = proj.resolve("src/main/java/com/example/demo/MyAccessor.java").readText()
        assertTrue(accTxt.contains("@Accessor(\"randomTicks\")"), accTxt)
        val loginTxt = proj.resolve("src/main/java/com/example/demo/LoginMixin.java").readText()
        assertTrue(loginTxt.contains("private String profile;"), loginTxt)
        assertTrue(loginTxt.contains("void startVerify(String p)"), loginTxt)
        assertTrue(loginTxt.contains("profile = p;"), loginTxt)
        assertTrue(loginTxt.contains("startVerify(profile);"), loginTxt)
    }

    @Test
    fun `converts DedicatedServer @Mod, FMLPaths, SimpleTier, convention Tags, and ModConfigSpec bridge`() {
        val proj = tempDir.resolve("m3-features-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/ServerOnlyMod.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.fml.loading.FMLPaths;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.common.SimpleTier;
                    import net.neoforged.neoforge.common.Tags;
                    import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;

                    @Mod(value = "demo_mod", dist = Dist.DEDICATED_SERVER)
                    public class ServerOnlyMod {
                        public static final ModConfigSpec SPEC = new ModConfigSpec.Builder().build();
                        public ServerOnlyMod(IEventBus bus, ModContainer container) {
                            container.registerConfig(ModConfig.Type.COMMON, SPEC);
                            NeoForge.EVENT_BUS.addListener(ServerAboutToStartEvent.class, (event) -> {
                                if (event.getServer() instanceof Object server) {
                                    var dir = FMLPaths.GAMEDIR.get();
                                }
                            });
                        }
                        public static Object tagRef() { return Tags.Items.INGOTS_COPPER; }
                        public static Object tierRef() {
                            return new SimpleTier(null, 190, 5.0F, 1.5F, 10, () -> null);
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk()
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val javaTxt = proj.resolve("src/main/java/com/example/demo/ServerOnlyMod.java").readText()
        assertTrue(javaTxt.contains("implements DedicatedServerModInitializer"), javaTxt)
        assertTrue(javaTxt.contains("public void onInitializeServer()"), javaTxt)
        assertTrue(javaTxt.contains("ServerLifecycleEvents.SERVER_STARTING.register("), javaTxt)
        assertTrue(javaTxt.contains("FabricLoader.getInstance().getGameDir()"), javaTxt)
        assertTrue(javaTxt.contains("ModPorterConfigSpec.register(\"demo_mod\", ModConfig.Type.COMMON, SPEC)"), javaTxt)
        assertTrue(javaTxt.contains("TagKey.of(RegistryKeys.ITEM, Identifier.of(\"c\", \"ingots/copper\"))"), javaTxt)
        assertTrue(javaTxt.contains("new ToolMaterial()"), javaTxt)
        assertFalse(javaTxt.contains("net.neoforged."), javaTxt)
        assertTrue(proj.resolve("src/main/java/com/example/demo/ModPorterConfigSpec.java").isRegularFile())

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"environment\": \"server\""), fmj)
        assertTrue(fmj.contains("\"server\": ["), fmj)
        assertTrue(javaTxt.contains("_mpServer instanceof Object server"), javaTxt)
    }

    @Test
    fun `preserves interpolated mod_id from original gradle properties after GradleBuildPass`() {
        val proj = tempDir.resolve("interpolated-id-mod")
        val templatesMeta = proj.resolve("src/main/templates/META-INF")
        Files.createDirectories(templatesMeta)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            "mod_id=interp_mod\nmod_name=Interp Mod\nmod_version=3.1.0\nmod_group_id=com.example.interp\nmod_license=MIT\nmod_authors=Author\nmod_description=Hello\nneo_version=21.1.230\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge { version = project.neo_version }\n"
        )
        templatesMeta.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="${'$'}{mod_license}"
            [[mods]]
            modId="${'$'}{mod_id}"
            version="${'$'}{mod_version}"
            displayName="${'$'}{mod_name}"
            authors="${'$'}{mod_authors}"
            description='''${'$'}{mod_description}'''
            """.trimIndent() + "\n"
        )
        val pkg = proj.resolve("src/main/java/com/example/interp")
        Files.createDirectories(pkg)
        pkg.resolve("InterpMod.java").writeText(
            """
            package com.example.interp;
            import net.neoforged.fml.common.Mod;
            @Mod("interp_mod")
            public class InterpMod {}
            """.trimIndent()
        )
        val sdk = testSdk()
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricResourcePass(sdk).apply(proj).refusals.isEmpty())
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"id\": \"interp_mod\""), fmj)
        assertTrue(fmj.contains("\"name\": \"Interp Mod\""), fmj)
        assertTrue(fmj.contains("\"license\": \"MIT\""), fmj)
        assertFalse(fmj.contains("\${mod_id}"), fmj)
    }

    @Test
    fun `converts interpolated accessTransformer filename after GradleBuildPass overwrites gradle properties`() {
        val proj = tempDir.resolve("interp-at-mod")
        val resMeta = proj.resolve("src/main/resources/META-INF")
        Files.createDirectories(resMeta)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            "mod_id=vel_demo\nmod_version=1.0.0\nmod_group_id=com.example.vel\nneo_version=21.1.230\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge { version = project.neo_version }\n"
        )
        resMeta.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="${'$'}{mod_id}"
            version="${'$'}{mod_version}"
            displayName="Vel Demo"
            [[accessTransformers]]
            file="${'$'}{mod_id}.accesstransformer.cfg"
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/resources/vel_demo.accesstransformer.cfg").writeText(
            "public net.minecraft.network.Connection address\n"
        )
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.network.Connection -> wd:
                java.net.SocketAddress address -> o
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	wd	net/minecraft/class_2535
            	f	Ljava/net/SocketAddress;	o	field_11653
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2535	net/minecraft/network/ClientConnection
            	f	Ljava/net/SocketAddress;	field_11653	address
            """.trimIndent(),
        )
        val sdk = testSdk(table)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected refusals: ${resRes.refusals}")
        val awFile = proj.resolve("src/main/resources/vel_demo.accesswidener")
        assertTrue(awFile.isRegularFile(), "Expected accesswidener file to be generated")
        assertTrue(awFile.readText().contains("accessible\tfield\tnet/minecraft/network/ClientConnection\taddress\tLjava/net/SocketAddress;"))
        assertFalse(proj.resolve("src/main/resources/vel_demo.accesstransformer.cfg").isRegularFile())
    }

    @Test
    fun `bridges PlayerInteractEvent RightClickBlock to UseBlockCallback and refuses TriState setUseBlock`() {
        val posProj = tempDir.resolve("interact-pos")
        writeNeoForgeProject(
            posProj,
            mapOf(
                "com/example/demo/InteractMod.java" to """
                    package com.example.demo;
                    import net.minecraft.world.InteractionResult;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
                    @EventBusSubscriber
                    public class InteractMod {
                        @SubscribeEvent
                        public static void onRightClick(PlayerInteractEvent.RightClickBlock event) {
                            if (event.getLevel().isClient()) {
                                return;
                            }
                            if (event.getEntity().isSneaking()) {
                                event.setCancellationResult(InteractionResult.SUCCESS);
                                event.setCanceled(true);
                            }
                        }
                    }
                """.trimIndent()
            )
        )
        val sdk = testSdk()
        val res = NeoForgeToFabricApiPass(sdk).apply(posProj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = posProj.resolve("src/main/java/com/example/demo/InteractMod.java").readText()
        assertTrue(out.contains("UseBlockCallback.EVENT.register"), out)
        assertTrue(out.contains("ActionResult onRightClick("), out)
        assertTrue(out.contains("_mpCanceled = true;"), out)
        assertFalse(out.contains("net.neoforged."), out)

        // Negative: unsupported TriState setUseBlock must fail closed
        val negProj = tempDir.resolve("interact-neg")
        writeNeoForgeProject(
            negProj,
            mapOf(
                "com/example/demo/BadInteract.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.common.util.TriState;
                    import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
                    @EventBusSubscriber
                    public class BadInteract {
                        @SubscribeEvent
                        public static void onClick(PlayerInteractEvent.RightClickBlock event) {
                            event.setUseBlock(TriState.FALSE);
                        }
                    }
                """.trimIndent()
            )
        )
        val negRes = NeoForgeToFabricApiPass(sdk).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, "Expected refusal: ${negRes.refusals}")
    }

    @Test
    fun `bridges EntityAttributeCreationEvent, SpawnPlacements, EntityRenderers, DeferredSpawnEggItem, and EventHooks across classes`() {
        val proj = tempDir.resolve("entity-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/EntityMod.java" to """
                    package com.example.demo;
                    import net.minecraft.world.item.CreativeModeTabs;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
                    @Mod("demo_mod")
                    public class EntityMod {
                        public EntityMod(IEventBus bus, Dist dist) {
                            DemoReg.ITEMS.register(bus);
                            bus.addListener(this::addTabs);
                            bus.addListener(DemoSetup::attrs);
                            bus.addListener(DemoSetup::spawns);
                            if (dist.isClient()) {
                                bus.addListener(DemoClient::renderers);
                                bus.addListener(DemoClient::layers);
                            }
                        }
                        private void addTabs(BuildCreativeModeTabContentsEvent event) {
                            if (event.getTabKey().equals(CreativeModeTabs.SPAWN_EGGS)) {
                                event.accept(DemoReg.EGG);
                            } else if (event.getTabKey() == CreativeModeTabs.COMBAT) {
                                event.insertAfter(DemoReg.EGG, DemoReg.EGG, null);
                            }
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoReg.java" to """
                    package com.example.demo;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.neoforge.common.DeferredSpawnEggItem;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class DemoReg {
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("demo_mod");
                        public static final DeferredItem<DeferredSpawnEggItem> EGG = ITEMS.register("mob_egg",
                            () -> new DeferredSpawnEggItem(null, 1, 2, new Item.Properties()));
                    }
                """.trimIndent(),
                "com/example/demo/DemoSetup.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.event.EventHooks;
                    import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
                    import net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent;
                    public class DemoSetup {
                        public static void attrs(EntityAttributeCreationEvent event) {
                            event.put(null, null);
                        }
                        public static void spawns(RegisterSpawnPlacementsEvent event) {
                            event.register(null, null, null, null, RegisterSpawnPlacementsEvent.Operation.AND);
                        }
                        public static boolean canGrief(Object lvl) {
                            return EventHooks.canEntityGrief(lvl, null);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.client.event.EntityRenderersEvent;
                    public class DemoClient {
                        public static void renderers(EntityRenderersEvent.RegisterRenderers event) {
                            event.registerEntityRenderer(null, null);
                        }
                        public static void layers(EntityRenderersEvent.RegisterLayerDefinitions event) {
                            event.registerLayerDefinition(null, null);
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk()
        val res = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val modSrc = proj.resolve("src/main/java/com/example/demo/EntityMod.java").readText()
        assertTrue(modSrc.contains("DemoSetup.attrs();"), modSrc)
        assertTrue(modSrc.contains("DemoSetup.spawns();"), modSrc)
        assertTrue(modSrc.contains("EnvType.CLIENT"), modSrc)
        assertTrue(modSrc.contains("DemoClient.renderers();"), modSrc)
        assertTrue(modSrc.contains("ItemGroupEvents.modifyEntriesEvent"), modSrc)
        assertTrue(modSrc.contains("entries.addAfter("), modSrc)
        assertFalse(modSrc.contains("EntityRendererRegistry"), "Client import must stay inside DemoClient")

        val setupSrc = proj.resolve("src/main/java/com/example/demo/DemoSetup.java").readText()
        assertTrue(setupSrc.contains("FabricDefaultAttributeRegistry.register("), setupSrc)
        assertTrue(setupSrc.contains("SpawnRestriction.register("), setupSrc)
        assertTrue(setupSrc.contains("GameRules.DO_MOB_GRIEFING"), setupSrc)
        assertFalse(setupSrc.contains("net.neoforged."), setupSrc)

        val clientSrc = proj.resolve("src/main/java/com/example/demo/DemoClient.java").readText()
        assertTrue(clientSrc.contains("EntityRendererRegistry.register("), clientSrc)
        assertTrue(clientSrc.contains("EntityModelLayerRegistry.registerModelLayer("), clientSrc)
        assertFalse(clientSrc.contains("net.neoforged."), clientSrc)

        val regSrc = proj.resolve("src/main/java/com/example/demo/DemoReg.java").readText()
        assertTrue(regSrc.contains("new SpawnEggItem("), regSrc)
        assertFalse(regSrc.contains("DeferredSpawnEggItem"), regSrc)
    }

    @Test
    fun `prefixes GameTestHolder templates and bridges neoforge add_spawns biome modifier or refuses unsupported types`() {
        val proj = tempDir.resolve("gt-bm-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.fml.common.Mod;
                    @Mod("demo_mod")
                    public class DemoMod {}
                """.trimIndent(),
                "com/example/demo/MyGameTests.java" to """
                    package com.example.demo;
                    import net.minecraft.test.GameTest;
                    import net.neoforged.neoforge.gametest.GameTestHolder;
                    @GameTestHolder("demo_mod")
                    public class MyGameTests {
                        @GameTest(templateName = "empty")
                        public static void check(Object h) {}
                    }
                """.trimIndent(),
            )
        )
        val bmDir = proj.resolve("src/generated/resources/data/demo_mod/neoforge/biome_modifier")
        Files.createDirectories(bmDir)
        bmDir.resolve("add_mob.json").writeText(
            """
            {
              "type": "neoforge:add_spawns",
              "biomes": "#minecraft:is_overworld",
              "spawners": { "type": "demo_mod:mob", "weight": 2, "minCount": 1, "maxCount": 4 }
            }
            """.trimIndent()
        )
        val sdk = testSdk()
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val bgTxt = proj.resolve("build.gradle").readText()
        assertTrue(bgTxt.contains("runDir \"build/gametest-run\""), bgTxt)
        assertTrue(bgTxt.contains("-Dfabric-api.gametest"), bgTxt)
        assertTrue(NeoForgeToFabricApiPass(sdk).apply(proj).refusals.isEmpty())
        val gtOut = proj.resolve("src/main/java/com/example/demo/MyGameTests.java").readText()
        assertTrue(gtOut.contains("\"demo_mod:mygametests.empty\""), gtOut)

        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected refusals: ${resRes.refusals}")
        val bmJava = proj.resolve("src/main/java/com/example/demo/ModPorterBiomeModifiers.java")
        assertTrue(bmJava.isRegularFile(), "Expected ModPorterBiomeModifiers.java")
        val bmSrc = bmJava.readText()
        assertTrue(bmSrc.contains("BiomeModifications.addSpawn("), bmSrc)
        assertTrue(bmSrc.contains("Identifier.of(\"demo_mod\", \"mob\")"), bmSrc)
        assertFalse(bmDir.resolve("add_mob.json").isRegularFile())
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"com.example.demo.ModPorterBiomeModifiers\""), fmj)

        // Negative: unsupported biome modifier type must fail closed
        val negProj = tempDir.resolve("bad-bm-mod")
        writeNeoForgeProject(negProj, emptyMap())
        val badBmDir = negProj.resolve("src/main/resources/data/demo_mod/neoforge/biome_modifier")
        Files.createDirectories(badBmDir)
        badBmDir.resolve("rm.json").writeText("""{"type":"neoforge:remove_features","biomes":"#minecraft:is_overworld"}""")
        val negRes = NeoForgeToFabricResourcePass(sdk).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-biome-modifier" }, "Expected biome modifier refusal: ${negRes.refusals}")
    }

    @Test
    fun `strips hybrid BlockTagsProvider inheritance while keeping static TagKey constants and strips GatherDataEvent method`() {
        val proj = tempDir.resolve("hybrid-dg-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/MyTags.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.common.data.BlockTagsProvider;
                    import net.neoforged.neoforge.common.data.ExistingFileHelper;
                    public class MyTags extends BlockTagsProvider {
                        public static final String TAG_ID = "demo_mod:custom";
                        public MyTags(Object out, ExistingFileHelper efh) { super(out, null, "demo_mod", efh); }
                        @Override protected void addTags(Object provider) {}
                    }
                """.trimIndent(),
                "com/example/demo/MyListener.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.data.event.GatherDataEvent;
                    import net.neoforged.neoforge.event.tick.ServerTickEvent;
                    @EventBusSubscriber
                    public class MyListener {
                        @SubscribeEvent
                        public static void datagen(GatherDataEvent event) {
                            new MyTags(null, null);
                        }
                        @SubscribeEvent
                        public static void onTick(ServerTickEvent.Post event) {
                            String id = MyTags.TAG_ID;
                            event.getServer().getTickCount();
                        }
                    }
                """.trimIndent(),
            )
        )
        val genRes = proj.resolve("src/generated/resources/data/demo_mod/tags/block")
        Files.createDirectories(genRes)
        genRes.resolve("custom.json").writeText("""{"values":[]}""")

        val sdk = testSdk()
        val res = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val tagsOut = proj.resolve("src/main/java/com/example/demo/MyTags.java").readText()
        assertTrue(tagsOut.contains("TAG_ID"), tagsOut)
        assertFalse(tagsOut.contains("BlockTagsProvider"), tagsOut)
        assertFalse(tagsOut.contains("net.neoforged."), tagsOut)
        val listenerOut = proj.resolve("src/main/java/com/example/demo/MyListener.java").readText()
        assertFalse(listenerOut.contains("GatherDataEvent"), listenerOut)
        assertTrue(listenerOut.contains("ServerTickEvents.END_SERVER_TICK.register"), listenerOut)
        assertFalse(listenerOut.contains("net.neoforged."), listenerOut)
    }

    @Test
    fun staticCreativeBuildersKeepTheirChainAndRespectLocalMethods() {
        for (member in listOf("builder", "*")) {
            val project = tempDir.resolve("static-tab-${member.length}")
            val file = "com/example/demo/Tabs.java"
            writeNeoForgeProject(project, mapOf(file to """
                package com.example.demo;
                import static net.minecraft.world.item.CreativeModeTab.$member;
                public class Tabs {
                    Object one = builder().title("first").build();
                    Object two = builder().title("second").build();
                    Object three = Other.builder();
                }
            """.trimIndent()))
            val result = NeoForgeToFabricMappingsPass(testSdk(tabMappings())).apply(project)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            val java = project.resolve("src/main/java").resolve(file).readText()
            for (label in listOf("first", "second")) {
                assertTrue(java.contains("net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup.builder().displayName(\"$label\")"), java)
            }
            assertFalse(java.contains("import static net.minecraft.item.ItemGroup.builder;"), java)
            assertTrue(java.contains("Other.builder()"), java)
        }
        val project = tempDir.resolve("local-builder")
        val file = "com/example/demo/Tabs.java"
        writeNeoForgeProject(project, mapOf(file to """
            package com.example.demo;
            import static net.minecraft.world.item.CreativeModeTab.*;
            public class Tabs {
                static Object builder() { return null; }
                Object own = builder();
            }
        """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(testSdk(tabMappings())).apply(project)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val java = project.resolve("src/main/java").resolve(file).readText()
        assertTrue(java.contains("own = builder()"), java)
        assertFalse(java.contains("FabricItemGroup"), java)
    }

    @Test
    fun refusesAmbiguousStaticBuildersAndTabOrderWithoutWrites() {
        for ((index, input) in listOf(
            Triple("import static other.Factory.*;", "", "builder()"),
            Triple("import static other.Factory.builder;", "", "builder()"),
            Triple("", "extends Parent", "builder()"),
            Triple("", "", "builder(row, 1)"),
            Triple("", "", "builder().withTabsBefore(key)"),
            Triple("", "", "CreativeModeTab.builder().title(\"x\").withTabsAfter(key)"),
        ).withIndex()) {
            val (imports, parent, call) = input
            val project = tempDir.resolve("unsafe-tab-$index")
            writeNeoForgeProject(project, mapOf("com/example/demo/Tabs.java" to """
                package com.example.demo;
                import net.minecraft.world.item.CreativeModeTab;
                import static net.minecraft.world.item.CreativeModeTab.*;
                $imports
                public class Tabs $parent { Object tab = $call; }
            """.trimIndent()))
            val before = snapshotProjectTree(project)
            val sdk = testSdk(tabMappings(), deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val result = NeoForgeToFabricMappingsPass(sdk).apply(project)
            val rule = if ("withTabs" in call) "neo2fabric.map.refuse-tab-order" else "neo2fabric.map.ambiguous"
            assertTrue(result.refusals.any { it.ruleId == rule }, "$input: ${result.refusals}")
            NeoForgeToFabricResourcePass(sdk).apply(project)
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    @Test
    fun refusesMissingTransitiveParentsOfClassesInterfacesAndAnonymousBuilders() {
        for ((i, source) in listOf(
            "class Parent extends Missing {} class Tabs extends Parent { Object x = builder(); }",
            "interface Parent extends Missing {} class Tabs implements Parent { Object x = builder(); }",
            "class Parent extends Missing {} class Tabs { Object x = new Parent() { Object y = builder(); }; }",
            "class Parent extends Missing {} class Tabs extends Parent { class Inner { Object x = builder(); } }",
        ).withIndex()) {
            val root = tempDir.resolve("transitive-tab-$i")
            writeNeoForgeProject(root, mapOf("demo/Tabs.java" to """
                package demo;
                import static net.minecraft.world.item.CreativeModeTab.builder;
                $source
            """.trimIndent()))
            assertAmbiguousWithoutWrites(root, testSdk(tabMappings()), "enclosing ancestry")
        }
    }

    private fun assertAmbiguousWithoutWrites(root: Path, sdk: NeoForgeToFabricSdkContext, reason: String) {
        val before = snapshotProjectTree(root)
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.any { it.ruleId == "neo2fabric.map.ambiguous" && reason in it.reason },
            result.refusals.toString())
        assertTrue(result.changes.isEmpty(), result.changes.toString())
        assertEquals(before, snapshotProjectTree(root))
    }

    private fun tabMappings() = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
        """
        net.minecraft.world.item.CreativeModeTab -> cta:
        net.minecraft.world.item.CreativeModeTab${'$'}Builder -> ctb:
            net.minecraft.world.item.CreativeModeTab${'$'}Builder title(java.lang.String) -> a
        """.trimIndent(),
        """
        tiny	2	0	official	intermediary
        c	cta	net/minecraft/class_1761
        c	ctb	net/minecraft/class_1761${'$'}class_7913
        	m	(Ljava/lang/String;)Lctb;	a	method_1
        """.trimIndent(),
        """
        tiny	2	0	intermediary	named
        c	net/minecraft/class_1761	net/minecraft/item/ItemGroup
        c	net/minecraft/class_1761${'$'}class_7913	net/minecraft/item/ItemGroup${'$'}Builder
        	m	(Ljava/lang/String;)Lnet/minecraft/class_1761${'$'}class_7913;	method_1	displayName
        """.trimIndent(),
    )

    @Test
    fun `maps overrides omitting Override annotation and inherited NameExpr fields plus CreativeModeTab builder`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.entity.monster.Slime -> ckn:
                int ID_SIZE -> b
                boolean isDealsDamage() -> g
            net.minecraft.world.item.CreativeModeTab -> cta:
                net.minecraft.world.item.CreativeModeTab${'$'}Builder builder() -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	ckn	net/minecraft/class_1621
            	f	I	b	field_7390
            	m	()Z	g	method_7163
            c	cta	net/minecraft/class_1761
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1621	net/minecraft/entity/mob/SlimeEntity
            	f	I	field_7390	SLIME_SIZE
            	m	()Z	method_7163	canAttack
            c	net/minecraft/class_1761	net/minecraft/item/ItemGroup
            """.trimIndent(),
        )
        val proj = tempDir.resolve("implicit-override-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/MySlime.java" to """
                    package com.example.demo;
                    import net.minecraft.world.entity.monster.Slime;
                    import net.minecraft.world.item.CreativeModeTab;
                    public class MySlime extends Slime {
                        protected boolean isDealsDamage() {
                            int s = ID_SIZE;
                            Object b = CreativeModeTab.builder();
                            return s > 0 && b != null;
                        }
                    }
                """.trimIndent()
            )
        )
        val sdk = testSdk(table)
        val res = NeoForgeToFabricMappingsPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/MySlime.java").readText()
        assertTrue(out.contains("protected boolean canAttack()"), out)
        assertTrue(out.contains("int s = SLIME_SIZE;"), out)
        assertTrue(out.contains("FabricItemGroup.builder()"), out)
    }

    @Test
    fun inheritedAndBoundedCallsUseTheDeclaringSdkClass() {
        val owner = "net.minecraft.world.entity.monster.Slime"
        val target = "net.minecraft.entity.mob.SlimeEntity"
        val table = NeoForgeToFabricSdkContext.MappingTable(mapOf(owner to target), mapOf(target to owner),
            mapOf((owner to "isDealsDamage") to listOf(
                NeoForgeToFabricSdkContext.MappedMethod(owner, "isDealsDamage", "canAttack", "()Z", "()Z")
            )), emptyMap())
        val root = tempDir.resolve("subclass")
        writeNeoForgeProject(root, mapOf("demo/Child.java" to """
            package demo;
            import $owner;
            public class Child extends Slime {
                boolean check(Child other) { return other.isDealsDamage(); }
                <T extends Slime> boolean bounded(T value) { return value.isDealsDamage(); }
                boolean isDealsDamage(int i) { return i > 0; }
                boolean local(Child other) { return other.isDealsDamage(1); }
            }
        """.trimIndent()))
        val report = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
        assertTrue(report.refusals.isEmpty(), report.refusals.toString())
        val text = root.resolve("src/main/java/demo/Child.java").readText()
        assertTrue("other.canAttack()" in text && "value.canAttack()" in text, text)
        assertTrue("other.isDealsDamage(1)" in text, text)
    }

    @Test
    fun transitiveProjectOverridesKeepDescriptorsWithAndWithoutOverrideAnnotations() {
        val owner = "net.minecraft.world.entity.monster.Slime"
        val target = "net.minecraft.entity.mob.SlimeEntity"
        val table = NeoForgeToFabricSdkContext.MappingTable(mapOf(owner to target), mapOf(target to owner),
            mapOf((owner to "isDealsDamage") to listOf(
                NeoForgeToFabricSdkContext.MappedMethod(owner, "isDealsDamage", "canAttack", "()Z", "()Z")
            )), emptyMap())
        for (annotated in listOf(true, false)) {
            val annotation = if (annotated) "@Override " else ""
            val root = tempDir.resolve("transitive-$annotated")
            writeNeoForgeProject(root, mapOf(
                "base/Child.java" to """
                    package base;
                    import $owner;
                    public class Child extends Slime {
                        ${annotation}public boolean isDealsDamage() { return true; }
                    }
                """.trimIndent(),
                "app/Grandchild.java" to """
                    package app;
                    import base.Child;
                    public class Grandchild extends Child {
                        ${annotation}public boolean isDealsDamage() { return false; }
                        boolean isDealsDamage(int i) { return i > 0; }
                        boolean check(Grandchild other) {
                            java.util.function.BooleanSupplier bound = other::isDealsDamage;
                            return other.isDealsDamage() && other.isDealsDamage(1);
                        }
                    }
                """.trimIndent(),
                "app/Holder.java" to """
                    package app;
                    import base.Child;
                    class Holder {
                        Child child = new Child() {
                            ${annotation}public boolean isDealsDamage() { return false; }
                            boolean isDealsDamage(int i) { return i > 0; }
                        };
                    }
                """.trimIndent(),
                "app/Leaf.java" to """
                    package app;
                    class Middle extends Grandchild {}
                    class Leaf extends Middle {
                        ${annotation}public boolean isDealsDamage() { return false; }
                    }
                """.trimIndent()
            ))
            val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            val java = root.resolve("src/main/java")
            for (path in listOf("base/Child.java", "app/Grandchild.java", "app/Leaf.java", "app/Holder.java")) {
                val text = java.resolve(path).readText()
                assertTrue("boolean canAttack()" in text && "boolean isDealsDamage()" !in text, text)
            }
            val holder = java.resolve("app/Holder.java").readText()
            assertTrue("boolean isDealsDamage(int i)" in holder, holder)
            val leaf = java.resolve("app/Grandchild.java").readText()
            assertTrue("bound = other::canAttack" in leaf, leaf)
            assertTrue("boolean isDealsDamage(int i)" in leaf && "other.canAttack() && other.isDealsDamage(1)" in leaf, leaf)
        }
    }

    private fun conflictingProbeMappings(
        left: String, right: String, descriptor: String = "(I)V",
    ): NeoForgeToFabricSdkContext.MappingTable {
        val classes = mapOf(left to "net.minecraft.target.A", right to "net.minecraft.target.B")
        return NeoForgeToFabricSdkContext.MappingTable(classes, classes.entries.associate { it.value to it.key },
            classes.keys.associate { owner ->
                (owner to "probe") to listOf(NeoForgeToFabricSdkContext.MappedMethod(
                    owner, "probe", if (owner == left) "alpha" else "beta", descriptor, descriptor))
            }, emptyMap())
    }

    @Test
    fun anonymousProjectOverridesRefuseConflictingOwnersAndWrongReturnDescriptors() {
        val left = "net.minecraft.test.Left"
        val right = "net.minecraft.test.Right"
        val table = conflictingProbeMappings(left, right)
        for ((parents, method, reason) in listOf(
            Triple("$left, $right", "public void probe(int i) {}", "Multiple SDK declarations"),
            Triple(left, "public int probe(int i) { return i; }", "Override return descriptor differs")
        )) {
            val root = tempDir.resolve("anonymous-${reason.substringBefore(' ')}")
            writeNeoForgeProject(root, mapOf(
                "demo/Child.java" to "package demo; interface Child extends $parents {}",
                "demo/Holder.java" to "package demo; class Holder { Child child = new Child() { $method }; }"
            ))
            val before = snapshotProjectTree(root)
            val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
            assertTrue(result.refusals.any { reason in it.reason }, result.refusals.toString())
            assertTrue(result.changes.isEmpty())
            assertEquals(before, snapshotProjectTree(root))
        }
    }

    @Test
    fun conflictingTransitiveOverrideOwnersRefuseBeforePublication() {
        val left = "net.minecraft.test.Left"
        val right = "net.minecraft.test.Right"
        val table = conflictingProbeMappings(left, right)
        val root = tempDir.resolve("ambiguous-ancestors")
        writeNeoForgeProject(root, mapOf("demo/Leaf.java" to """
            package demo;
            interface A extends $left {}
            interface B extends $right {}
            class Leaf implements A, B {
                public void probe(int i) {}
                public void probe(String s) {}
            }
        """.trimIndent()))
        val before = snapshotProjectTree(root)
        val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
        assertTrue(result.refusals.any { "Multiple SDK declarations" in it.reason }, result.refusals.toString())
        assertTrue(result.changes.isEmpty())
        assertEquals(before, snapshotProjectTree(root))

        val leaf = root.resolve("src/main/java/demo/Leaf.java")
        leaf.writeText(leaf.readText().replace("implements A, B", "implements A"))
        val unique = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
        assertTrue(unique.refusals.isEmpty(), unique.refusals.toString())
        val text = leaf.readText()
        assertTrue("void alpha(int i)" in text && "void probe(String s)" in text, text)
    }

    @Test
    fun projectOverrideBindsCallsAndReferencesAcrossFilesWithoutRenamingLocalOverloads() {
        val owner = "net.minecraft.world.entity.monster.Slime"
        val target = "net.minecraft.entity.mob.SlimeEntity"
        val table = NeoForgeToFabricSdkContext.MappingTable(mapOf(owner to target), mapOf(target to owner),
            mapOf((owner to "isDealsDamage") to listOf(
                NeoForgeToFabricSdkContext.MappedMethod(owner, "isDealsDamage", "canAttack", "()Z", "()Z")
            )), emptyMap())
        val root = tempDir.resolve("project-override")
        writeNeoForgeProject(root, mapOf(
            "demo/Caller.java" to """
                package demo;
                class Caller {
                    boolean check(Child other) {
                        java.util.function.BooleanSupplier mapped = other::isDealsDamage;
                        java.util.function.Predicate<Child> unbound = Child::isDealsDamage;
                        java.util.function.IntPredicate local = other::isDealsDamage;
                        return other.isDealsDamage() && other.isDealsDamage(1);
                    }
                }
            """.trimIndent(),
            "demo/Child.java" to """
                package demo;
                import $owner;
                public class Child extends Slime {
                    @Override public boolean isDealsDamage() { return true; }
                    boolean isDealsDamage(int i) { return i > 0; }
                    boolean check(Child other) { return other.isDealsDamage() && this.isDealsDamage(); }
                }
            """.trimIndent()
        ))
        val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val child = root.resolve("src/main/java/demo/Child.java").readText()
        assertTrue("boolean canAttack()" in child && "boolean isDealsDamage(int i)" in child, child)
        assertTrue("other.canAttack() && this.canAttack()" in child, child)
        val caller = root.resolve("src/main/java/demo/Caller.java").readText()
        assertTrue("unbound = Child::canAttack" in caller, caller)
        assertTrue("mapped = other::canAttack" in caller && "local = other::isDealsDamage" in caller, caller)
        assertTrue("other.canAttack() && other.isDealsDamage(1)" in caller, caller)
    }

    @Test
    fun mixinShadowCallsRequireTheResolvedDescriptorAndDeclaringType() {
        val owner = "net.minecraft.test.ProbeTarget"
        val target = "net.minecraft.test.MappedTarget"
        val table = NeoForgeToFabricSdkContext.MappingTable(mapOf(owner to target), mapOf(target to owner),
            mapOf((owner to "probe") to listOf(
                NeoForgeToFabricSdkContext.MappedMethod(owner, "probe", "mapped", "(I)V", "(I)V")
            )), emptyMap())
        val root = tempDir.resolve("shadow-overload")
        writeNeoForgeProject(root, mapOf("demo/ProbeMixin.java" to """
            package demo;
            import $owner;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin(ProbeTarget.class)
            abstract class ProbeMixin {
                @Shadow abstract void probe(int i);
                void probe(String s) {}
                void check() { probe(1); this.probe(2); probe("local"); this.probe("stillLocal"); }
                class Nested {
                    void probe(int i) {}
                    void check() { this.probe(3); }
                }
            }
        """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/ProbeMixin.java").readText()
        assertTrue("void mapped(int i)" in text && "mapped(1);" in text && "this.mapped(2);" in text, text)
        assertTrue("void probe(String s)" in text && "this.probe(3);" in text, text)
        assertTrue("probe(\"local\");" in text && "this.probe(\"stillLocal\");" in text, text)
    }

    private fun probeSdk(body: String, vararg mappings: Pair<String, String>): NeoForgeToFabricSdkContext {
        val owner = "net.minecraft.test.Probe"
        val target = "net.minecraft.target.MappedProbe"
        val table = NeoForgeToFabricSdkContext.MappingTable(mapOf(owner to target), mapOf(target to owner),
            mapOf((owner to "probe") to mappings.map { (desc, name) ->
                NeoForgeToFabricSdkContext.MappedMethod(owner, "probe", name, desc, desc)
            }), emptyMap())
        val sources = mappingFixtureSources(table)
        sources.resolve("net/minecraft/test/Probe.java").writeText("package net.minecraft.test; public class Probe { $body }")
        return NeoForgeToFabricSdkContext(sdkPair = null, overrideMappingTable = table,
            overrideTargetClasspath = testTargetSdkClasspath(), fixtureSourceRoot = sources)
    }

    @Test
    fun oneUnresolvedOverloadInvalidatesTheEntireCandidateSet() {
        for ((i, broken) in listOf(
            "public Missing probe(long n) { return null; }",
            "public void probe(Missing n) {}",
            "public <T extends Missing> void probe(T n) {}",
            "public <T extends U, U extends T> void probe(T n) {}",
        ).withIndex()) {
            val root = tempDir.resolve("broken-overload-$i")
            writeNeoForgeProject(root, mapOf("demo/Use.java" to """
                package demo;
                import net.minecraft.test.Probe;
                class Use { void run(Probe value) { value.probe(1); } }
            """.trimIndent()))
            val sdk = probeSdk("public void probe(int n) {} $broken", "(I)V" to "mapped")
            assertAmbiguousWithoutWrites(root, sdk, "method candidates")
        }
    }

    @Test
    fun incompleteArgumentHierarchyCannotEliminateAnOverload() {
        val root = tempDir.resolve("broken-assignability")
        writeNeoForgeProject(root, mapOf("demo/Use.java" to """
            package demo;
            import net.minecraft.test.Probe;
            class Input extends Missing {}
            class Use { void run(Probe value, Input arg) { value.probe(arg); } }
        """.trimIndent()))
        val sdk = probeSdk("public void probe(Object x) {} public void probe(Runnable x) {}",
            "(Ljava/lang/Object;)V" to "mapped")
        assertAmbiguousWithoutWrites(root, sdk, "method candidates")
    }

    @Test
    fun inheritedCallsRequireCompleteReceiverAncestryAndDistinctDeclaringOwners() {
        val left = "net.minecraft.test.Left"
        val right = "net.minecraft.test.Right"
        for ((i, parents) in listOf(
            "interface Parent extends Missing {} interface Both extends Left, Parent {}",
            "interface Both extends Left, Right {}",
            "interface Both extends Right, Left {}",
        ).withIndex()) {
            val root = tempDir.resolve("unproven-receiver-$i")
            writeNeoForgeProject(root, mapOf("demo/Use.java" to """
                package demo;
                import $left;
                import $right;
                $parents
                class Use { void run(Both value) { value.probe(1); } }
            """.trimIndent()))
            assertAmbiguousWithoutWrites(root, testSdk(conflictingProbeMappings(left, right)), "method candidates")
        }
    }

    @Test
    fun implicitCallsRefuseConflictingInheritedOwnersInEitherOrder() {
        val left = "net.minecraft.test.Left"
        val right = "net.minecraft.test.Right"
        for ((i, source) in listOf(
            "abstract class Both implements Left, Right { void run() { probe(1); } }",
            "abstract class Both implements Right, Left { void run() { probe(1); } }",
            "abstract class Both implements Left, Right { class Inner { void run() { probe(1); } } }",
            "abstract class Both implements Left, Right { Runnable r = new Runnable() { public void run() { probe(1); } }; }",
        ).withIndex()) {
            val root = tempDir.resolve("implicit-conflict-$i")
            writeNeoForgeProject(root, mapOf("demo/Both.java" to """
                package demo;
                import $left;
                import $right;
                $source
            """.trimIndent()))
            assertAmbiguousWithoutWrites(root, testSdk(conflictingProbeMappings(left, right)), "method candidates for probe")
        }
    }

    private val probeInterfaceOrders = listOf(
        "External, Left, Right", "External, Right, Left",
        "Left, External, Right", "Left, Right, External",
        "Right, External, Left", "Right, Left, External",
    )

    @Test
    fun externalOwnerCannotMaskConflictingInheritedMappingsInAnyOrder() {
        for ((i, order) in probeInterfaceOrders.withIndex()) {
            for (receiver in listOf("", "this.")) {
                val root = tempDir.resolve("external-conflict-$i-${receiver.length}")
                writeNeoForgeProject(root, mapOf("demo/Both.java" to """
                    package demo;
                    import external.External;
                    import net.minecraft.test.Left;
                    import net.minecraft.test.Right;
                    abstract class Both implements $order { void run() { ${receiver}probe(1); } }
                """.trimIndent()))
                assertAmbiguousWithoutWrites(root, externalProbeSdk(), "method candidates for probe")
            }
        }
    }

    @Test
    fun covariantReturnsCannotMaskConflictingInheritedMappingsInAnyOrder() {
        for ((i, order) in probeInterfaceOrders.withIndex()) {
            val root = tempDir.resolve("covariant-conflict-$i")
            writeNeoForgeProject(root, mapOf("demo/Both.java" to """
                package demo;
                import external.External;
                import net.minecraft.test.Left;
                import net.minecraft.test.Right;
                abstract class Both implements $order { Integer run() { return probe(1); } }
            """.trimIndent()))
            assertAmbiguousWithoutWrites(root, externalProbeSdk(covariant = true), "method candidates for probe")
        }
    }

    private fun inheritedProbeSdk(
        descriptor: String, externalDeclaration: String, interfaceDeclaration: (String) -> String,
    ): NeoForgeToFabricSdkContext {
        val table = conflictingProbeMappings("net.minecraft.test.Left", "net.minecraft.test.Right", descriptor)
        val sources = mappingFixtureSources(table)
        Files.createDirectories(sources.resolve("external")).resolve("External.java").writeText(
            "package external; public $externalDeclaration")
        for (name in listOf("Left", "Right")) {
            sources.resolve("net/minecraft/test/$name.java").writeText(
                "package net.minecraft.test; public ${interfaceDeclaration(name)}")
        }
        return NeoForgeToFabricSdkContext(sdkPair = null, overrideMappingTable = table,
            overrideTargetClasspath = testTargetSdkClasspath(), fixtureSourceRoot = sources)
    }

    @Test
    fun concreteSuperclassCannotMaskSpecializedInterfaceOwnersInEitherOrder() {
        for (order in listOf("Left<String>, Right<String>", "Right<String>, Left<String>")) {
            for (receiver in listOf("", "this.")) {
                val root = tempDir.resolve("specialized-interfaces-${order.substringBefore('<')}-${receiver.length}")
                writeNeoForgeProject(root, mapOf("demo/Both.java" to """
                    package demo;
                    import external.External;
                    import net.minecraft.test.Left;
                    import net.minecraft.test.Right;
                    final class Both extends External implements $order {
                        Integer run() { return ${receiver}probe("x"); }
                    }
                """.trimIndent()))
                val sdk = inheritedProbeSdk(
                    "(Ljava/lang/Object;)Ljava/lang/Number;",
                    "class External { public Integer probe(String s) { return 1; } }",
                ) { "interface $it<T> { Number probe(T s); }" }
                assertAmbiguousWithoutWrites(root, sdk, "method candidates for probe")
            }
        }
    }

    @Test
    fun specializedSuperclassCannotMaskAnInterfaceOwner() {
        val root = tempDir.resolve("specialized-superclass")
        writeNeoForgeProject(root, mapOf("demo/Both.java" to """
            package demo;
            import external.External;
            import net.minecraft.test.Left;
            final class Both extends External<String> implements Left {
                Integer run() { return probe("x"); }
            }
        """.trimIndent()))
        val sdk = inheritedProbeSdk(
            "(Ljava/lang/String;)Ljava/lang/Number;",
            "class External<T> { public Integer probe(T s) { return 1; } }",
        ) { "interface $it { Number probe(String s); }" }
        assertAmbiguousWithoutWrites(root, sdk, "method candidates for probe")
    }

    @Test
    fun distinctInheritedOverloadsRenameOnlyTheMappedStringCall() {
        val root = tempDir.resolve("distinct-inherited-overloads")
        writeNeoForgeProject(root, mapOf("demo/Both.java" to """
            package demo;
            import external.External;
            import net.minecraft.test.Left;
            abstract class Both extends External implements Left {
                void run(Object obj) { probe("x"); probe(obj); }
            }
        """.trimIndent()))
        val sdk = inheritedProbeSdk(
            "(Ljava/lang/String;)V",
            "class External { public void probe(Object obj) {} }",
        ) { "interface $it { void probe(String s); }" }
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Both.java").readText()
        assertTrue("alpha(\"x\");" in text && "probe(obj);" in text, text)
    }

    private fun assertSpecializedProbeConflict(
        interfaceMethod: String, erasedParameter: String, concreteParameter: String, typeArgument: String = "String",
    ) {
        val root = Files.createTempDirectory(tempDir, "specialized-probe-")
        writeNeoForgeProject(root, mapOf("demo/Both.java" to """
            package demo;
            import external.External;
            import net.minecraft.test.Left;
            final class Both extends External implements Left<$typeArgument> {
                Integer run($concreteParameter xs) { return probe(xs); }
            }
        """.trimIndent()))
        val sdk = inheritedProbeSdk(
            "($erasedParameter)Ljava/lang/Number;",
            "class External { public Integer probe($concreteParameter s) { return 1; } }",
        ) { "interface $it<T> { $interfaceMethod }" }
        assertAmbiguousWithoutWrites(root, sdk, "method candidates for probe")
    }

    @Test
    fun concreteSuperclassCannotMaskSpecializedArrayOrVarargOwners() {
        assertSpecializedProbeConflict("Number probe(T[] s);", "[Ljava/lang/Object;", "String[]")
        assertSpecializedProbeConflict("Number probe(T[][] s);", "[[Ljava/lang/Object;", "String[][]")
        assertSpecializedProbeConflict("Number probe(T... s);", "[Ljava/lang/Object;", "String[]")
        assertSpecializedProbeConflict("Number probe(T[] s);", "[Ljava/lang/Object;", "String[][]", "String[]")
    }

    @Test
    fun concreteSuperclassCannotMaskReceiverBoundMethodParameters() {
        assertSpecializedProbeConflict("<U extends T> Number probe(U s);", "Ljava/lang/Object;", "String")
        assertSpecializedProbeConflict("<U extends T> Number probe(U[] s);", "[Ljava/lang/Object;", "String[]")
    }

    @Test
    fun distinctInheritedArrayOverloadsRenameOnlyTheMappedStringArrayCall() {
        val root = tempDir.resolve("distinct-inherited-array-overloads")
        writeNeoForgeProject(root, mapOf("demo/Both.java" to """
            package demo;
            import external.External;
            import net.minecraft.test.Left;
            abstract class Both extends External implements Left {
                void run(String[] xs, Object[] objects) { probe(xs); probe(objects); }
            }
        """.trimIndent()))
        val sdk = inheritedProbeSdk(
            "([Ljava/lang/String;)V",
            "class External { public void probe(Object[] s) {} }",
        ) { "interface $it { void probe(String[] s); }" }
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Both.java").readText()
        assertTrue("alpha(xs);" in text && "probe(objects);" in text, text)
    }

    @Test
    fun concreteSuperclassCannotMaskAnArrayInsideAList() {
        assertSpecializedProbeConflict(
            "Number probe(java.util.List<T[]> s);", "Ljava/util/List;", "java.util.List<String[]>",
        )
    }

    @Test
    fun concreteSuperclassCannotMaskAnArrayInsideAWildcardBound() {
        assertSpecializedProbeConflict(
            "Number probe(java.util.List<? extends T[]> s);", "Ljava/util/List;", "java.util.List<? extends String[]>",
        )
    }

    @Test
    fun concreteSuperclassCannotMaskRepeatedVariablesInsideNestedArrayArguments() {
        assertSpecializedProbeConflict(
            "Number probe(java.util.Map<T, java.util.List<T[][]>> s);", "Ljava/util/Map;",
            "java.util.Map<String, java.util.List<String[][]>>",
        )
    }

    @Test
    fun repeatedVariablesInSiblingArgumentsAreNotSubstitutionCycles() {
        val root = tempDir.resolve("repeated-type-arguments")
        writeNeoForgeProject(root, mapOf("demo/Both.java" to """
            package demo;
            import net.minecraft.test.Left;
            abstract class Both implements Left<String> {
                void run(java.util.Map<String, java.util.List<String[][]>> xs) { probe(xs); }
            }
        """.trimIndent()))
        val sdk = inheritedProbeSdk("(Ljava/util/Map;)V", "class External {}") {
            "interface $it<T> { void probe(java.util.Map<T, java.util.List<T[][]>> s); }"
        }
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Both.java").readText()
        assertTrue("alpha(xs);" in text, text)
    }

    @Test
    fun distinctInheritedListOverloadsRenameOnlyTheMappedStringArrayCall() {
        val root = tempDir.resolve("distinct-inherited-list-overloads")
        writeNeoForgeProject(root, mapOf("demo/Both.java" to """
            package demo;
            import external.External;
            import net.minecraft.test.Left;
            import java.util.List;
            abstract class Both extends External implements Left<String> {
                void run(List<String[]> xs, List<Integer[]> integers) { probe(xs); probe(integers); }
            }
        """.trimIndent()))
        // Both accept a single list. The empty varargs tail keeps their JVM erasures distinct.
        val sdk = inheritedProbeSdk(
            "(Ljava/util/List;)V",
            "class External { public void probe(java.util.List<Integer[]> s, Object... rest) {} }",
        ) { "interface $it<T> { void probe(java.util.List<T[]> s); }" }
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Both.java").readText()
        assertTrue("alpha(xs);" in text && "probe(integers);" in text, text)
    }

    @Test
    fun rawSuperclassCannotMaskAnInterfaceMethodWithGenericArrayElements() {
        val root = tempDir.resolve("raw-superclass-generic-array-elements")
        writeNeoForgeProject(root, mapOf("demo/Both.java" to """
            package demo;
            import external.External;
            import net.minecraft.test.Left;
            import java.util.List;
            final class Both extends External implements Left<String> {
                Integer run(List<String[]> xs) { return probe(xs); }
            }
        """.trimIndent()))
        val sdk = inheritedProbeSdk(
            "(Ljava/util/List;)Ljava/lang/Number;",
            "class External { public Integer probe(java.util.List s) { return 1; } }",
        ) { "interface $it<T> { <U extends T> Number probe(java.util.List<U[]> s); }" }
        assertAmbiguousWithoutWrites(root, sdk, "method candidates for probe")
    }

    // Keep these declarations on the solver's fixture path, outside projectOwners.
    private fun externalProbeSdk(covariant: Boolean = false): NeoForgeToFabricSdkContext {
        val left = "net.minecraft.test.Left"
        val descriptor = if (covariant) "(I)Ljava/lang/Integer;" else "(I)V"
        val base = conflictingProbeMappings(left, "net.minecraft.test.Right", descriptor)
        val append = NeoForgeToFabricSdkContext.MappedMethod(left, "append", "addValue", "(I)V", "(I)V")
        val table = NeoForgeToFabricSdkContext.MappingTable(base.mojangToYarnClass, base.yarnToMojangClass,
            base.methodsByOwnerAndName + ((left to "append") to listOf(append)), emptyMap())
        val sources = mappingFixtureSources(table)
        val mappedReturn = if (covariant) "Integer" else "void"
        val externalReturn = if (covariant) "Number" else "void"
        sources.resolve("net/minecraft/test/Left.java").writeText(
            "package net.minecraft.test; public interface Left { $mappedReturn probe(int i); void append(int i); }")
        sources.resolve("net/minecraft/test/Right.java").writeText(
            "package net.minecraft.test; public interface Right { $mappedReturn probe(int i); }")
        val external = Files.createDirectories(sources.resolve("external"))
        for (name in listOf("External", "Other")) {
            external.resolve("$name.java").writeText(
                "package external; public interface $name { $externalReturn probe(int i); }")
        }
        external.resolve("ExternalOnly.java").writeText(
            "package external; public interface ExternalOnly extends External, Other {}")
        return NeoForgeToFabricSdkContext(sdkPair = null, overrideMappingTable = table,
            overrideTargetClasspath = testTargetSdkClasspath(), fixtureSourceRoot = sources)
    }

    @Test
    fun externalOnlyReceiversIgnoreMappedNamesEvenWithMultipleExternalOwners() {
        val root = tempDir.resolve("external-only")
        writeNeoForgeProject(root, mapOf("demo/Use.java" to """
            package demo;
            import external.ExternalOnly;
            import net.minecraft.test.Left;
            abstract class Use implements ExternalOnly {
                void run(ExternalOnly other, StringBuilder text, Left mapped) {
                    probe(1);
                    other.probe(2);
                    text.append(3);
                    mapped.append(4);
                }
            }
        """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(externalProbeSdk()).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Use.java").readText()
        assertTrue("probe(1);" in text && "other.probe(2);" in text, text)
        assertTrue("text.append(3);" in text && "mapped.addValue(4);" in text, text)
    }

    @Test
    fun externalOnlyIntersectionLeavesTheCallUnchangedWithAMappedImport() {
        val root = tempDir.resolve("external-intersection")
        writeNeoForgeProject(root, mapOf("demo/Use.java" to """
            package demo;
            import external.ExternalOnly;
            import net.minecraft.test.Left;
            class Use {
                <T extends ExternalOnly & java.io.Serializable> void run(T value) { value.probe(1); }
                void mapped(Left other) { other.probe(2); }
            }
        """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(externalProbeSdk()).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Use.java").readText()
        assertTrue("value.probe(1);" in text && "other.alpha(2);" in text, text)
    }

    @Test
    fun aMappedSecondBoundRequiresAUniqueReceiver() {
        val root = tempDir.resolve("mapped-intersection")
        writeNeoForgeProject(root, mapOf("demo/Use.java" to """
            package demo;
            import external.ExternalOnly;
            import net.minecraft.test.Left;
            class Use {
                <T extends ExternalOnly & Left> void run(T value) { value.probe(1); }
            }
        """.trimIndent()))
        assertAmbiguousWithoutWrites(root, externalProbeSdk(), "method candidates for probe")
    }

    @Test
    fun nonInheritedMethodsNeitherCompeteWithLeftNorHideAnEnclosingReceiver() {
        val left = "net.minecraft.test.Left"
        val table = conflictingProbeMappings(left, "net.minecraft.test.Right")
        for ((i, noise) in listOf(
            "interface Noise { static void probe(int i) {} }",
            "interface Noise { private void probe(int i) {} }",
            "class Noise { private void probe(int i) {} }",
            "class Noise extends other.Base {}",
        ).withIndex()) {
            val root = tempDir.resolve("non-inherited-$i")
            val isInterface = noise.startsWith("interface")
            val parents = if (isInterface) "implements Left, Noise" else "extends Noise implements Left"
            val innerParent = if (isInterface) "implements Noise" else "extends Noise"
            writeNeoForgeProject(root, mapOf(
                "other/Base.java" to "package other; public class Base { void probe(int i) {} }",
                "demo/Only.java" to """
                    package demo;
                    import $left;
                    $noise
                    abstract class Only $parents {
                        void run() { probe(1); this.probe(2); }
                        class Inner $innerParent { void run() { probe(3); } }
                    }
                """.trimIndent(),
            ))
            val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
            assertTrue(result.refusals.isEmpty(), "$noise: ${result.refusals}")
            val text = root.resolve("src/main/java/demo/Only.java").readText()
            assertTrue("alpha(1);" in text && "this.alpha(2);" in text && "alpha(3);" in text, text)
        }
    }

    @Test
    fun returningToTheDeclaringPackageDoesNotRestoreALostPackagePrivateMethod() {
        val root = tempDir.resolve("package-private-gap")
        val left = "net.minecraft.test.Left"
        writeNeoForgeProject(root, mapOf(
            "p/Base.java" to "package p; public class Base { void probe() {} }",
            "q/Mid.java" to "package q; public class Mid extends p.Base {}",
            "p/Outer.java" to """
                package p;
                import $left;
                abstract class Outer implements Left {
                    class Inner extends q.Mid {
                        void run() { probe(1); }
                    }
                }
            """.trimIndent(),
        ))
        val result = NeoForgeToFabricMappingsPass(testSdk(conflictingProbeMappings(left, "net.minecraft.test.Right")))
            .apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/p/Outer.java").readText()
        assertTrue("alpha(1);" in text, text)
    }

    @Test
    fun anonymousAndMethodLocalClassesUseTheirOwnReceiverInStaticAndInstanceMethods() {
        val root = tempDir.resolve("method-scoped-receivers")
        writeNeoForgeProject(root, mapOf("demo/Outer.java" to """
            package demo;
            import net.minecraft.test.Probe;
            class Outer {
                void instance() {
                    Probe p = new Probe() { void run() { probe(1); } };
                    class Local extends Probe { void run() { probe(2); } }
                }
                static void shared() {
                    Probe p = new Probe() { void run() { probe(3); } };
                    class Local extends Probe { void run() { probe(4); } }
                }
            }
        """.trimIndent()))
        val sdk = probeSdk("public void probe(int i) {}", "(I)V" to "mapped")
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Outer.java").readText()
        for (i in 1..4) assertTrue("mapped($i);" in text, text)
    }

    @Test
    fun methodLocalClassesRequireCompleteAndUnambiguousParentEdges() {
        val left = "net.minecraft.test.Left"
        val right = "net.minecraft.test.Right"
        for ((i, parents) in listOf("Left, Missing", "Left, Right").withIndex()) {
            val root = tempDir.resolve("method-local-parents-$i")
            writeNeoForgeProject(root, mapOf("demo/Outer.java" to """
                package demo;
                import $left;
                import $right;
                class Outer {
                    static void make() {
                        abstract class Local implements $parents { void run() { probe(1); } }
                    }
                }
            """.trimIndent()))
            assertAmbiguousWithoutWrites(root, testSdk(conflictingProbeMappings(left, right)), "method candidates for probe")
        }
    }

    @Test
    fun anonymousAndMethodLocalClassesReachAnOuterInstanceOnlyInInstanceMethods() {
        val left = "net.minecraft.test.Left"
        val table = conflictingProbeMappings(left, "net.minecraft.test.Right")
        for ((i, body) in listOf(
            "Runnable r = new Runnable() { public void run() { probe(1); } };",
            "class Local { void run() { probe(1); } }",
        ).withIndex()) {
            for (modifier in listOf("", "static")) {
                val root = tempDir.resolve("method-outer-$i-$modifier")
                writeNeoForgeProject(root, mapOf("demo/Outer.java" to """
                    package demo;
                    import $left;
                    abstract class Outer implements Left { $modifier void make() { $body } }
                """.trimIndent()))
                if (modifier == "static") {
                    assertAmbiguousWithoutWrites(root, testSdk(table), "method candidates for probe")
                } else {
                    val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(root)
                    assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                    val text = root.resolve("src/main/java/demo/Outer.java").readText()
                    assertTrue("alpha(1);" in text, text)
                }
            }
        }
    }

    @Test
    fun implicitCallsUseOnlyTheNearestProvidingInstance() {
        val left = "net.minecraft.test.Left"
        val right = "net.minecraft.test.Right"
        val root = tempDir.resolve("implicit-single-owner")
        writeNeoForgeProject(root, mapOf("demo/Outer.java" to """
            package demo;
            import $left;
            import $right;
            abstract class Outer implements Left {
                void run() { probe(1); }
                class Inner { void run() { probe(2); } }
                abstract class LocalOwner implements Right { void run() { probe(3); } }
                static abstract class Nested implements Right { void run() { probe(4); } }
            }
        """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(testSdk(conflictingProbeMappings(left, right))).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Outer.java").readText()
        assertTrue("alpha(1);" in text && "alpha(2);" in text, text)
        assertTrue("beta(3);" in text && "beta(4);" in text, text)
        assertFalse("probe(" in text, text)
    }

    @Test
    fun implicitInstanceCallsCannotCrossStaticBoundaries() {
        val left = "net.minecraft.test.Left"
        val right = "net.minecraft.test.Right"
        for ((i, member) in listOf(
            "static void run() { probe(1); }",
            "static class Nested { void run() { probe(1); } }",
            "static Runnable r = () -> probe(1);",
            "static { probe(1); }",
        ).withIndex()) {
            val root = tempDir.resolve("implicit-static-$i")
            writeNeoForgeProject(root, mapOf("demo/Outer.java" to """
                package demo;
                import $left;
                abstract class Outer implements Left { $member }
            """.trimIndent()))
            assertAmbiguousWithoutWrites(root, testSdk(conflictingProbeMappings(left, right)), "method candidates for probe")
        }
    }

    @Test
    fun streamForEachAndGenericRecordAccessorsUseConcreteReceiverArguments() {
        val root = tempDir.resolve("generic-stream")
        writeNeoForgeProject(root, mapOf(
            "demo/Box.java" to """
                package demo;
                import java.util.stream.Stream;
                public record Box<T>(T value, Stream<T> elements) {}
            """.trimIndent(),
            "demo/Use.java" to """
                package demo;
                import java.util.stream.Stream;
                import net.minecraft.test.Probe;
                class Use {
                    void run(Stream<Probe> values, Box<Probe> box) {
                        values.forEach(p -> p.probe());
                        box.value().probe();
                        box.elements().forEach(q -> q.probe());
                    }
                }
            """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(probeSdk("public void probe() {}", "()V" to "mapped")).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Use.java").readText()
        assertTrue("values.forEach(p -> p.mapped())" in text, text)
        assertTrue("box.value().mapped()" in text && "box.elements().forEach(q -> q.mapped())" in text, text)
    }

    @Test
    fun primitiveStreamConsumersSelectTheirOwnOverloads() {
        val root = tempDir.resolve("primitive-streams")
        writeNeoForgeProject(root, mapOf("demo/Use.java" to """
            package demo;
            import java.util.stream.*;
            import net.minecraft.test.Probe;
            class Use {
                void run(Probe p, IntStream ints, LongStream longs, DoubleStream doubles) {
                    ints.forEach(i -> p.probe(i));
                    longs.forEach(l -> p.probe(l));
                    doubles.forEach(d -> p.probe(d));
                }
            }
        """.trimIndent()))
        val sdk = probeSdk("public void probe(int x) {} public void probe(long x) {} public void probe(double x) {}",
            "(I)V" to "takeInt", "(J)V" to "takeLong", "(D)V" to "takeDouble")
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Use.java").readText()
        assertTrue("p.takeInt(i)" in text && "p.takeLong(l)" in text && "p.takeDouble(d)" in text, text)
    }

    @Test
    fun refusesCompetingForEachSamInsteadOfBorrowingIterableElementType() {
        val root = tempDir.resolve("ambiguous-consumer")
        writeNeoForgeProject(root, mapOf("demo/Use.java" to """
            package demo;
            import net.minecraft.test.Probe;
            interface Other { void accept(String value); }
            interface Both extends Iterable<Probe> { void forEach(Other other); }
            class Use { void run(Both values) { values.forEach(p -> p.probe()); } }
        """.trimIndent()))
        assertAmbiguousWithoutWrites(root, probeSdk("public void probe() {}", "()V" to "mapped"), "method candidates")
    }

    @Test
    fun chainedTypeVariableBoundsEraseToNumberForParametersAndReturn() {
        val root = tempDir.resolve("chained-erasure")
        val method = "public <T extends Number, U extends T> U probe(U value) { return value; }"
        writeNeoForgeProject(root, mapOf("demo/Child.java" to """
            package demo;
            import net.minecraft.test.Probe;
            public class Child extends Probe { @Override $method }
        """.trimIndent()))
        val sdk = probeSdk(method, "(Ljava/lang/Number;)Ljava/lang/Number;" to "mapped")
        val result = NeoForgeToFabricMappingsPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/demo/Child.java").readText()
        assertTrue("U mapped(U value)" in text, text)
    }

    @Test
    fun methodSelectionRequiresOneDescriptorEvenWithIdenticalTargetNames() {
        val parent = "net.minecraft.test.Parent"
        val child = "net.minecraft.test.Child"
        fun method(owner: String, desc: String) =
            NeoForgeToFabricSdkContext.MappedMethod(owner, "probe", "mapped", desc, desc)
        val inherited = method(parent, "(Ljava/lang/String;)V")
        val local = method(child, "(I)V")
        val array = method(child, "([I)V")
        val names = mapOf(parent to parent, child to child)
        val table = NeoForgeToFabricSdkContext.MappingTable(names, names, mapOf(
            (child to "probe") to listOf(local, array), (parent to "probe") to listOf(inherited)), emptyMap())
        assertEquals(inherited, table.resolveUniqueMethod(child, "probe", 1, listOf(parent), listOf("java.lang.String")))
        assertEquals(array, table.resolveUniqueMethod(child, "probe", 1, descriptor = "([I)V"))
        assertNull(table.resolveUniqueMethod(child, "probe", 1))
        assertNull(table.resolveUniqueMethod(child, "probe", 1, descriptor = "(I)Z"))
        assertNull(table.resolveUniqueMethod(child, "probe", 3))
        assertNull(table.resolveUniqueMethod(child, "probe", 0))
    }

    @Test
    fun missingOrConflictingSdkOwnersNeverAuthorizeMemberRewrites() {
        val a = "net.minecraft.test.Owner"
        val b = "net.minecraft.other.Owner"
        val child = "net.minecraft.test.Child"
        fun method(owner: String) = NeoForgeToFabricSdkContext.MappedMethod(owner, "probe", "mapped", "()V", "()V")
        fun field(owner: String) = NeoForgeToFabricSdkContext.MappedField(owner, "flag", "mappedFlag", "I", "I")
        val classes = mapOf(a to "net.minecraft.target.A", b to "net.minecraft.target.B", child to child)
        val table = NeoForgeToFabricSdkContext.MappingTable(classes, classes.entries.associate { it.value to it.key },
            mapOf((a to "probe") to listOf(method(a)), (b to "probe") to listOf(method(b)),
                (a to "open") to listOf(NeoForgeToFabricSdkContext.MappedMethod(a, "open", "open",
                    "()Lnet/minecraft/test/Owner;", "()Lnet/minecraft/target/A;"))),
            mapOf((a to "flag") to listOf(field(a)), (b to "flag") to listOf(field(b))))
        assertEquals(method(a), table.resolveUniqueMethod(child, "probe", 0, listOf(a)))
        for (order in listOf(listOf(a, b), listOf(b, a))) {
            assertNull(table.resolveUniqueMethod(child, "probe", 0, order))
            assertNull(table.resolveUniqueField(child, "flag", order))
        }
        for ((index, source) in listOf(
            // Only a mapping descriptor suggests the result of open. It has no source declaration.
            "import $a; class Case { void f() { Owner.open().probe(); } }",
            "import $a; import $b; class Case { void f(Owner o) { o.probe(); } }",
            "import net.minecraft.test.*; class Case { void f() { Owner.open().probe(); } }",
            "class Case { void f() { net.minecraft.test.Owner.open().probe(); } }",
            "import net.minecraft.test.*; import net.minecraft.other.*; class Case { Owner o; }",
        ).withIndex()) {
            val project = tempDir.resolve("unbound-$index")
            writeNeoForgeProject(project, mapOf("demo/Case.java" to "package demo; $source"))
            val before = snapshotProjectTree(project)
            val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(project)
            assertTrue(result.refusals.any { it.ruleId == "neo2fabric.map.ambiguous" }, source)
            assertTrue(result.changes.isEmpty())
            assertEquals(before, snapshotProjectTree(project))
        }
        val project = tempDir.resolve("bound")
        writeNeoForgeProject(project, mapOf("demo/Case.java" to """
            package demo;
            import $a;
            class Case {
                static class Local { void probe() {} }
                void f(Owner bound, Local other) { bound.probe(); other.probe(); }
            }
        """.trimIndent()))
        val result = NeoForgeToFabricMappingsPass(testSdk(table)).apply(project)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val output = project.resolve("src/main/java/demo/Case.java").readText()
        assertTrue("bound.mapped()" in output && "other.probe()" in output, output)
    }

    @Test
    fun `maps com mojang blaze3d classes and solver-bound fluent builder calls`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            com.mojang.blaze3d.vertex.PoseStack -> fbi:
                void scale(float,float,float) -> a
            com.mojang.blaze3d.platform.InputConstants -> fay:
                int KEY_G -> a
            net.minecraft.world.entity.EntityType${'$'}Builder -> bsq${'$'}a:
                net.minecraft.world.entity.EntityType${'$'}Builder of(java.lang.Object,java.lang.Object) -> a
                net.minecraft.world.entity.EntityType${'$'}Builder sized(float,float) -> a
                net.minecraft.world.entity.EntityType${'$'}Builder eyeHeight(float) -> a
                net.minecraft.world.entity.EntityType${'$'}Builder clientTrackingRange(int) -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	fbi	net/minecraft/class_4587
            	m	(FFF)V	a	method_22905
            c	fay	net/minecraft/class_3675
            	f	I	a	field_16237
            c	bsq${'$'}a	net/minecraft/class_1299${'$'}class_1300
            	m	(Ljava/lang/Object;Ljava/lang/Object;)Lbsq${'$'}a;	a	method_20814
            	m	(FF)Lbsq${'$'}a;	a	method_17687
            	m	(F)Lbsq${'$'}a;	a	method_55687
            	m	(I)Lbsq${'$'}a;	a	method_27299
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_4587	net/minecraft/client/util/math/MatrixStack
            	m	(FFF)V	method_22905	scale
            c	net/minecraft/class_3675	net/minecraft/client/util/InputUtil
            	f	I	field_16237	GLFW_KEY_G
            c	net/minecraft/class_1299${'$'}class_1300	net/minecraft/entity/EntityType${'$'}Builder
            	m	(Ljava/lang/Object;Ljava/lang/Object;)Lnet/minecraft/class_1299${'$'}class_1300;	method_20814	create
            	m	(FF)Lnet/minecraft/class_1299${'$'}class_1300;	method_17687	dimensions
            	m	(F)Lnet/minecraft/class_1299${'$'}class_1300;	method_55687	eyeHeight
            	m	(I)Lnet/minecraft/class_1299${'$'}class_1300;	method_27299	maxTrackingRange
            """.trimIndent(),
        )
        val proj = tempDir.resolve("blaze3d-chain-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/RenderAndEntity.java" to """
                    package com.example.demo;
                    import com.mojang.blaze3d.platform.InputConstants;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.world.entity.EntityType;
                    public class RenderAndEntity {
                        public static final int K = InputConstants.KEY_G;
                        public static void draw(PoseStack pose) { pose.scale(1f, 1f, 1f); }
                        public static Object make() {
                            return EntityType.Builder.<Object>of(null, null).sized(0.5F, 0.5F).eyeHeight(0.3F).clientTrackingRange(10);
                        }
                    }
                """.trimIndent()
            )
        )
        val sdk = testSdk(table)
        val res = NeoForgeToFabricMappingsPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/RenderAndEntity.java").readText()
        assertTrue(out.contains("import net.minecraft.client.util.math.MatrixStack;"), out)
        assertTrue(out.contains("import net.minecraft.client.util.InputUtil;"), out)
        assertTrue(out.contains("InputUtil.GLFW_KEY_G"), out)
        assertTrue(out.contains("draw(MatrixStack pose)"), out)
        assertTrue(out.contains(".dimensions(0.5F, 0.5F)"), out)
        assertTrue(out.contains(".maxTrackingRange(10)"), out)
    }

    @Test
    fun `handles instance EVENT_BUS register, ServerLifecycleHooks holder, ArgumentTypeRegistry, onSleepFinished, and templateNamespace`() {
        val proj = tempDir.resolve("instance-bus-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/SleepMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    @Mod("demo_mod")
                    public class SleepMod {
                        public SleepMod(IEventBus bus) {
                            ArgReg.register(bus);
                            NeoForge.EVENT_BUS.register(new TickWorker());
                        }
                    }
                """.trimIndent(),
                "com/example/demo/ArgReg.java" to """
                    package com.example.demo;
                    import net.minecraft.core.registries.Registries;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class ArgReg {
                        private static final DeferredRegister<Object> ARGS = DeferredRegister.create(Registries.COMMAND_ARGUMENT_TYPE, "demo_mod");
                        static {
                            ARGS.register("my_arg", () -> ArgumentTypes.registerByClass(String.class, null));
                        }
                        public static void register(IEventBus bus) { ARGS.register(bus); }
                    }
                """.trimIndent(),
                "com/example/demo/TickWorker.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.EventHooks;
                    import net.neoforged.neoforge.event.tick.ServerTickEvent;
                    import net.neoforged.neoforge.server.ServerLifecycleHooks;
                    public class TickWorker {
                        @SubscribeEvent
                        public void onTick(ServerTickEvent.Post event) {
                            Object s = ServerLifecycleHooks.getCurrentServer();
                            long t = EventHooks.onSleepFinished(null, 24000L, 1000L);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/BuiltInGt.java" to """
                    package com.example.demo;
                    import net.minecraft.test.GameTest;
                    import net.neoforged.neoforge.gametest.GameTestHolder;
                    @GameTestHolder("demo_mod")
                    public class BuiltInGt {
                        @GameTest(templateNamespace = "neoforge", templateName = "floor_3x3x3")
                        public static void loads(Object h) {}
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk()
        val res = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val modOut = proj.resolve("src/main/java/com/example/demo/SleepMod.java").readText()
        assertTrue(modOut.contains("var _mpListener"), modOut)
        assertTrue(modOut.contains("ServerTickEvents.END_SERVER_TICK.register"), modOut)
        val argOut = proj.resolve("src/main/java/com/example/demo/ArgReg.java").readText()
        assertTrue(argOut.contains("ArgumentTypeRegistry.registerArgumentType("), argOut)
        val workerOut = proj.resolve("src/main/java/com/example/demo/TickWorker.java").readText()
        assertTrue(workerOut.contains("ModPorterServerHolder.getCurrentServer()"), workerOut)
        assertTrue(workerOut.contains("long t = 24000L;"), workerOut)
        assertTrue(proj.resolve("src/main/java/com/example/demo/ModPorterServerHolder.java").isRegularFile())
        val gtOut = proj.resolve("src/main/java/com/example/demo/BuiltInGt.java").readText()
        assertTrue(gtOut.contains("\"fabric-gametest-api-v1:empty\""), gtOut)
        assertFalse(gtOut.contains("templateNamespace"), gtOut)
    }

    @Test
    fun `bridges RegisterParticleProvidersEvent, dual Mod+EventBusSubscriber, and addListener ModConfigEvent Loading`() {
        val proj = tempDir.resolve("particle-cfg-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/ClientMod.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.event.config.ModConfigEvent;
                    import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    @Mod(value = "demo_mod", dist = Dist.CLIENT)
                    @EventBusSubscriber(modid = "demo_mod", value = Dist.CLIENT)
                    public class ClientMod {
                        public static final ModConfigSpec SPEC = new ModConfigSpec.Builder().build();
                        public ClientMod(IEventBus bus) {
                            bus.addListener(this::onCfgLoad);
                        }
                        public void onCfgLoad(ModConfigEvent.Loading event) {}
                        @SubscribeEvent
                        public static void regParticles(RegisterParticleProvidersEvent event) {
                            event.registerSpriteSet(null, null);
                        }
                    }
                """.trimIndent()
            )
        )
        val sdk = testSdk()
        val res = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/ClientMod.java").readText()
        assertTrue(out.contains("ParticleFactoryRegistry.getInstance().register("), out)
        assertTrue(out.contains("ModPorterConfigSpec.addLoadingListener(this::onCfgLoad)"), out)
        assertFalse(out.contains("@EventBusSubscriber"), out)
        assertFalse(out.contains("net.neoforged."), out)
    }

    @Test
    fun `infers untyped lambda param types from Collection generics and rewrites RightClickBlock helper methods plus FMLLoadCompleteEvent`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.server.level.ServerPlayer -> aqv:
                float getYRot() -> dE
                void stopSleepInBed(boolean,boolean) -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	aqv	net/minecraft/class_3222
            	m	()F	dE	method_36454
            	m	(ZZ)V	a	method_7358
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_3222	net/minecraft/server/network/ServerPlayerEntity
            	m	()F	method_36454	getYaw
            	m	(ZZ)V	method_7358	wakeUp
            """.trimIndent(),
        )
        val proj = tempDir.resolve("lambda-and-helper-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/LambdaMod.java" to """
                    package com.example.demo;
                    import java.util.TreeSet;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.world.InteractionResult;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock;
                    @Mod("demo_mod")
                    public class LambdaMod {
                        public LambdaMod(IEventBus bus) {
                            bus.addListener(this::onComplete);
                            NeoForge.EVENT_BUS.register(this);
                        }
                        public void onComplete(FMLLoadCompleteEvent event) {
                            event.enqueueWork(() -> {});
                        }
                        public static void wakeAll(TreeSet<ServerPlayer> players) {
                            players.forEach(p -> {
                                float y = p.getYRot();
                                p.stopSleepInBed(false, false);
                            });
                        }
                        @SubscribeEvent
                        public void onUse(RightClickBlock event) {
                            if (event.getLevel().isClientSide())
                                doLight(event, true);
                            else
                                doLight(event, false);
                        }
                        public static void doLight(RightClickBlock event, boolean flag) {
                            if (flag) {
                                event.setCancellationResult(InteractionResult.SUCCESS);
                                event.setCanceled(true);
                            }
                        }
                    }
                """.trimIndent()
            )
        )
        val sdk = testSdk(table)
        assertTrue(NeoForgeToFabricMappingsPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/LambdaMod.java").readText()
        assertTrue(out.contains("p.getYaw()"), out)
        assertTrue(out.contains("p.wakeUp(false, false)"), out)
        assertTrue(out.contains("onComplete();"), out)
        assertTrue(out.contains("ActionResult doLight(PlayerEntity _mpPlayer"), out)
        assertTrue(out.contains("doLight(_mpPlayer, _mpWorld, _mpHand, _mpHitResult, true)"), out)
        assertTrue(out.contains("doLight(_mpPlayer, _mpWorld, _mpHand, _mpHitResult, false)"), out)
        assertTrue(out.contains("UseBlockCallback.EVENT.register"), out)
        assertFalse(out.contains("net.neoforged."), out)
    }

    @Test
    fun `bridges standalone NeoForge EVENT_BUS addListener LootTableLoadEvent to LootTableEvents MODIFY, strips dead MDK imports, and refuses unsupported members`() {
        val proj = tempDir.resolve("loot-table-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoLoot.java" to """
                    package com.example.demo;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.level.storage.loot.LootPool;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.LootTableLoadEvent;
                    public final class DemoLoot {
                        public static void register() {
                            NeoForge.EVENT_BUS.addListener(DemoLoot::onLootLoad);
                        }
                        private static void onLootLoad(final LootTableLoadEvent event) {
                            ResourceLocation id = event.getName();
                            if (id != null) {
                                event.getTable().addPool(LootPool.lootPool().build());
                            }
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk()
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val okOut = proj.resolve("src/main/java/com/example/demo/DemoLoot.java").readText()
        assertTrue(okOut.contains("LootTableEvents.MODIFY.register((key, tableBuilder, source, registries) -> onLootLoad(key, tableBuilder, source, registries));"), okOut)
        assertTrue(okOut.contains("_mpKey.getValue()"), okOut)
        assertTrue(okOut.contains("_mpTableBuilder.pool("), okOut)
        assertFalse(okOut.contains("net.neoforged."), okOut)

        val badProj = tempDir.resolve("loot-table-bad-mod")
        writeNeoForgeProject(
            badProj,
            mapOf(
                "com/example/demo/BadLoot.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.LootTableLoadEvent;
                    public final class BadLoot {
                        public static void register() {
                            NeoForge.EVENT_BUS.addListener(BadLoot::onBadLoot);
                        }
                        private static void onBadLoot(final LootTableLoadEvent event) {
                            event.setTable(null);
                        }
                    }
                """.trimIndent(),
            )
        )
        val beforeBad = snapshotProjectTree(badProj)
        val badRes = NeoForgeToFabricApiPass(testSdk()).apply(badProj)
        assertTrue(badRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" && it.reason.contains("LootTableLoadEvent") }, "Expected refusal for setTable: ${badRes.refusals}")
        assertEquals(beforeBad, snapshotProjectTree(badProj), "Refused LootTableLoadEvent must leave zero disk mutation")
    }

    @Test
    fun `rewrites new SimpleParticleType to FabricParticleTypes simple and converts DeferredBlock helper methods across classes`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.core.particles.SimpleParticleType -> lp:
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	lp	net/minecraft/class_2400
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2400	net/minecraft/particle/SimpleParticleType
            """.trimIndent(),
        )
        val proj = tempDir.resolve("particle-and-block-helper-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/ModItems.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class ModItems {
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("demo_mod");
                    }
                """.trimIndent(),
                "com/example/demo/ModBlocks.java" to """
                    package com.example.demo;
                    import java.util.function.Supplier;
                    import net.minecraft.world.item.BlockItem;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.level.block.Block;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.neoforge.registries.DeferredBlock;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class ModBlocks {
                        public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("demo_mod");
                        private static <T extends Block> DeferredBlock<T> registerBlock(String name, Supplier<T> block) {
                            DeferredBlock<T> toReturn = BLOCKS.register(name, block);
                            registerBlockItem(name, toReturn);
                            return toReturn;
                        }
                        private static <T extends Block> void registerBlockItem(String name, DeferredBlock<T> block) {
                            ModItems.ITEMS.register(name, () -> new BlockItem(block.get(), new Item.Properties()));
                        }
                        public static void register(IEventBus bus) { BLOCKS.register(bus); }
                    }
                """.trimIndent(),
                "com/example/demo/ModParticles.java" to """
                    package com.example.demo;
                    import net.minecraft.core.particles.SimpleParticleType;
                    public class ModParticles {
                        public static final SimpleParticleType BEAM = new SimpleParticleType(true);
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table)
        assertTrue(NeoForgeToFabricMappingsPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")
        val blocksOut = proj.resolve("src/main/java/com/example/demo/ModBlocks.java").readText()
        assertTrue(blocksOut.contains("private static <T extends Block> T registerBlock"), blocksOut)
        assertTrue(blocksOut.contains("Registry.register(Registries.BLOCK, Identifier.of(\"demo_mod\", name), (block).get())"), blocksOut)
        assertTrue(blocksOut.contains("Registry.register(Registries.ITEM, Identifier.of(\"demo_mod\", name), new BlockItem(block, new Item.Properties()))"), blocksOut)
        assertFalse(blocksOut.contains("DeferredBlock"), blocksOut)
        assertFalse(blocksOut.contains("net.neoforged."), blocksOut)
        val particlesOut = proj.resolve("src/main/java/com/example/demo/ModParticles.java").readText()
        assertTrue(particlesOut.contains("import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;"), particlesOut)
        assertTrue(particlesOut.contains("FabricParticleTypes.simple(true)"), particlesOut)
    }

    @Test
    fun `maps fields on InstanceOf TypePatternExpr variables and retargets itemMatches on unwrapped DeferredItem to isOf`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.entity.LivingEntity -> btn:
                boolean hasImpulse -> av
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	btn	net/minecraft/class_1309
            	f	Z	av	field_6007
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1309	net/minecraft/entity/LivingEntity
            	f	Z	field_6007	velocityDirty
            """.trimIndent(),
        )
        val proj = tempDir.resolve("pattern-field-and-itemmatches")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/ModItems.java" to """
                    package com.example.demo;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class ModItems {
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("demo_mod");
                        public static final DeferredItem<Item> RUNE = ITEMS.registerSimpleItem("rune");
                    }
                """.trimIndent(),
                "com/example/demo/WandHelper.java" to """
                    package com.example.demo;
                    import net.minecraft.world.entity.LivingEntity;
                    public class WandHelper {
                        public static boolean check(Object e, net.minecraft.item.ItemStack s) {
                            if (e instanceof LivingEntity living) {
                                living.hasImpulse = true;
                            }
                            return s.itemMatches(ModItems.RUNE);
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table)
        assertTrue(NeoForgeToFabricMappingsPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/WandHelper.java").readText()
        assertTrue(out.contains("living.velocityDirty = true;"), out)
        assertTrue(out.contains("return s.isOf(ModItems.RUNE);"), out)
    }

    @Test
    fun `bridges Play RegisterPayloadHandlersEvent, IPayloadContext, PacketDistributor and refuses configuration payloads or unsupported IPayloadContext members`() {
        val proj = tempDir.resolve("networking-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/NetMod.java" to """
                    package com.example.demo;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.network.PacketDistributor;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    import net.neoforged.neoforge.network.registration.PayloadRegistrar;
                    @Mod("demo_mod")
                    public class NetMod {
                        public NetMod(IEventBus bus) {
                            bus.addListener(this::registerPayloads);
                        }
                        private void registerPayloads(final RegisterPayloadHandlersEvent event) {
                            final PayloadRegistrar registrar = event.registrar("1").optional();
                            registrar.playToServer(MyPacket.TYPE, MyPacket.CODEC, NetMod::handleServer);
                            registrar.playToClient(MyPacket.TYPE, MyPacket.CODEC, NetMod::handleClient);
                        }
                        public static void handleServer(MyPacket pkt, IPayloadContext ctx) {
                            ctx.enqueueWork(() -> {
                                if (ctx.player() instanceof ServerPlayer sp) {
                                    PacketDistributor.sendToPlayer(sp, pkt);
                                    PacketDistributor.sendToAllPlayers(pkt);
                                }
                            });
                        }
                        public static void handleClient(MyPacket pkt, IPayloadContext ctx) {
                            ctx.enqueueWork(() -> PacketDistributor.sendToServer(pkt));
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk()
        val res = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/NetMod.java").readText()
        assertTrue(out.contains("ModPorterPayloadContext.registerPlayToServer(MyPacket.TYPE, MyPacket.CODEC, NetMod::handleServer);"), out)
        assertTrue(out.contains("ModPorterPayloadContext.registerPlayToClient(MyPacket.TYPE, MyPacket.CODEC, NetMod::handleClient);"), out)
        assertTrue(out.contains("handleServer(MyPacket pkt, ModPorterPayloadContext ctx)"), out)
        assertTrue(out.contains("ModPorterPacketDistributor.sendToPlayer(sp, pkt)"), out)
        assertTrue(out.contains("ModPorterPacketDistributor.sendToAllPlayers(pkt)"), out)
        assertTrue(out.contains("ModPorterPacketDistributor.sendToServer(pkt)"), out)
        assertFalse(out.contains("net.neoforged."), out)
        assertTrue(proj.resolve("src/main/java/com/example/demo/ModPorterPayloadContext.java").isRegularFile())
        assertTrue(proj.resolve("src/main/java/com/example/demo/ModPorterClientNetworking.java").isRegularFile())
        assertTrue(proj.resolve("src/main/java/com/example/demo/ModPorterPacketDistributor.java").isRegularFile())
        assertTrue(proj.resolve("src/main/java/com/example/demo/ModPorterServerHolder.java").isRegularFile())

        // Negative test 1: configurationToClient payload must be explicitly refused
        val badConfigProj = tempDir.resolve("bad-config-net-mod")
        writeNeoForgeProject(
            badConfigProj,
            mapOf(
                "com/example/demo/BadNet.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    @Mod("demo_mod")
                    public class BadNet {
                        public BadNet(IEventBus bus) { bus.addListener(this::reg); }
                        private void reg(RegisterPayloadHandlersEvent event) {
                            event.registrar("1").configurationToClient(null, null, null);
                        }
                    }
                """.trimIndent(),
            )
        )
        val badCfgRes = NeoForgeToFabricApiPass(testSdk()).apply(badConfigProj)
        assertTrue(badCfgRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-networking" && it.reason.contains("configurationToClient") }, "Expected refusal: ${badCfgRes.refusals}")

        // Negative test 2: unsupported IPayloadContext.flow() must be explicitly refused
        val badCtxProj = tempDir.resolve("bad-ctx-net-mod")
        writeNeoForgeProject(
            badCtxProj,
            mapOf(
                "com/example/demo/BadCtx.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public class BadCtx {
                        public static void handle(Object p, IPayloadContext ctx) {
                            Object f = ctx.flow();
                        }
                    }
                """.trimIndent(),
            )
        )
        val badCtxRes = NeoForgeToFabricApiPass(testSdk()).apply(badCtxProj)
        assertTrue(badCtxRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-networking" && it.reason.contains("IPayloadContext.flow") }, "Expected refusal: ${badCtxRes.refusals}")
    }

    @Test
    fun `bridges RegisterMenuScreensEvent to HandledScreens register and explicitly refuses IMenuTypeExtension`() {
        val proj = tempDir.resolve("menu-screen-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/MenuClient.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
                    @EventBusSubscriber(modid = "demo_mod", value = Dist.CLIENT)
                    public class MenuClient {
                        @SubscribeEvent
                        public static void registerScreens(RegisterMenuScreensEvent event) {
                            event.register(ModMenus.MY_MENU, MyScreen::new);
                        }
                    }
                """.trimIndent(),
            )
        )
        val okRes = NeoForgeToFabricApiPass(testSdk()).apply(proj)
        assertTrue(okRes.refusals.isEmpty(), "Unexpected refusals: ${okRes.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/MenuClient.java").readText()
        assertTrue(out.contains("import net.minecraft.client.gui.screen.ingame.HandledScreens;"), out)
        assertTrue(out.contains("HandledScreens.register(ModMenus.MY_MENU, MyScreen::new);"), out)
        assertFalse(out.contains("net.neoforged."), out)

        // Negative test: IMenuTypeExtension raw buffer opening data must be explicitly refused
        val badMenuProj = tempDir.resolve("bad-extended-menu-mod")
        writeNeoForgeProject(
            badMenuProj,
            mapOf(
                "com/example/demo/BadMenu.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
                    public class BadMenu {
                        public static Object make() { return IMenuTypeExtension.create(null); }
                    }
                """.trimIndent(),
            )
        )
        val badMenuRes = NeoForgeToFabricApiPass(testSdk()).apply(badMenuProj)
        assertTrue(badMenuRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-extended-menu" }, "Expected refusal: ${badMenuRes.refusals}")
    }

    @Test
    fun `explicitly refuses missing mod version, missing maven group, and missing license instead of guessing defaults`() {
        val proj = tempDir.resolve("missing-metadata-mod")
        val resDir = proj.resolve("src/main/resources/META-INF")
        Files.createDirectories(resDir)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            """
            mod_id=missing_meta
            neo_version=21.1.230
            minecraft_version=1.21.1
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            neoForge {
                version = project.neo_version
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"

            [[mods]]
            modId="missing_meta"
            displayName="Missing Meta"
            """.trimIndent() + "\n"
        )

        val parsed = NeoForgeToFabricProjectLayout.parseModsToml(resDir.resolve("neoforge.mods.toml").readText(), emptyMap())
        assertNull(parsed.license)
        assertNull(parsed.mods.single().version)
        assertNull(parsed.mods.single().license)

        val sdk = testSdk()
        val gradleRes = NeoForgeToFabricGradleBuildPass(sdk).apply(proj)
        assertTrue(
            gradleRes.refusals.any { it.ruleId == "neo2fabric.gradle.refuse-missing-metadata" && it.reason.contains("version") },
            "Expected missing version refusal: ${gradleRes.refusals}"
        )
        assertTrue(
            gradleRes.refusals.any { it.ruleId == "neo2fabric.gradle.refuse-missing-metadata" && it.reason.contains("Maven group") },
            "Expected missing group refusal: ${gradleRes.refusals}"
        )

        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(
            resRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-missing-metadata" && it.reason.contains("version") },
            "Expected resource missing version refusal: ${resRes.refusals}"
        )
        assertTrue(
            resRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-missing-metadata" && it.reason.contains("license") },
            "Expected resource missing license refusal: ${resRes.refusals}"
        )
        assertFalse(proj.resolve("src/main/resources/fabric.mod.json").isRegularFile())
    }

    @Test
    fun `maps varargs Mojang methods like Shapes or to VoxelShapes union and bridges ClientPlayerNetworkEvent LoggingOut`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.phys.shapes.VoxelShape -> exv:
            net.minecraft.world.phys.shapes.Shapes -> exs:
                net.minecraft.world.phys.shapes.VoxelShape or(net.minecraft.world.phys.shapes.VoxelShape,net.minecraft.world.phys.shapes.VoxelShape[]) -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	exv	net/minecraft/class_265
            c	exs	net/minecraft/class_259
            	m	(Lexv;[Lexv;)Lexv;	a	method_17786
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_265	net/minecraft/util/shape/VoxelShape
            c	net/minecraft/class_259	net/minecraft/util/shape/VoxelShapes
            	m	(Lnet/minecraft/class_265;[Lnet/minecraft/class_265;)Lnet/minecraft/class_265;	method_17786	union
            """.trimIndent(),
        )
        val proj = tempDir.resolve("varargs-and-client-conn")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/ShapeAndClient.java" to """
                    package com.example.demo;
                    import net.minecraft.world.phys.shapes.Shapes;
                    import net.minecraft.world.phys.shapes.VoxelShape;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.registries.NeoForgeRegistries;
                    @EventBusSubscriber(modid = "demo_mod", value = Dist.CLIENT)
                    public class ShapeAndClient {
                        public static VoxelShape combine(VoxelShape a, VoxelShape b, VoxelShape c) {
                            return Shapes.or(a, b, c);
                        }
                        @SubscribeEvent
                        public static void onDisconnect(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) {
                            System.out.println("bye");
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table)
        assertTrue(NeoForgeToFabricMappingsPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/ShapeAndClient.java").readText()
        assertTrue(out.contains("return VoxelShapes.union(a, b, c);"), out)
        assertTrue(out.contains("ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> onDisconnect());"), out)
        assertFalse(out.contains("net.neoforged."), out)
    }

    @Test
    fun `preserves uncommented third-party Maven repositories and pure-Java dependency coordinates while skipping commented and publishing blocks`() {
        val proj = tempDir.resolve("extra-maven-dep-mod")
        writeNeoForgeProject(proj, emptyMap())
        proj.resolve("build.gradle").writeText(
            """
            plugins { id 'net.neoforged.moddev' version '2.0.140' }
            repositories {
                mavenLocal()
                maven { url 'https://repo.bluecolored.de/releases' }
                // maven { url 'https://commented.example.com/maven' }
            }
            dependencies {
                implementation 'de.bluecolored:bluemap-api:2.7.4'
                // compileOnly 'mezz.jei:jei-1.21.1-common-api:19.0.0'
            }
            publishing {
                repositories {
                    maven { url 'https://should-not-copy.example.com/repo' }
                }
            }
            """.trimIndent() + "\n"
        )
        val sdk = testSdk()
        val res = NeoForgeToFabricGradleBuildPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("build.gradle").readText()
        assertTrue(out.contains("maven { url = 'https://repo.bluecolored.de/releases' }"), out)
        assertTrue(out.contains("implementation \"de.bluecolored:bluemap-api:2.7.4\""), out)
        assertFalse(out.contains("commented.example.com"), out)
        assertFalse(out.contains("should-not-copy.example.com"), out)
        assertFalse(out.contains("mezz.jei"), out)
    }

    @Test
    fun localEnvironmentNamesAreValuesEvenInsideInterpolations() {
        val dollar = '$'
        for (name in listOf("environmentVariable", "environmentVariablesPrefixedBy", "getenv")) {
            val local = "def $name = 'fixed'\nprintln $name\nprintln \"$dollar$name $dollar{$name}\""
            assertFalse(NeoForgeToFabricProjectLayout.usesHostEnvironment(local), local)
            for (read in listOf("$name('KEY')", "$name 'KEY'", "providers.$name('KEY')",
                "providers?.$name('KEY')", "providers.'$name'('KEY')", "println \"$dollar{providers.$name('KEY')}\"")) {
                assertTrue(NeoForgeToFabricProjectLayout.usesHostEnvironment("$local\n$read"), read)
            }
        }
    }

    @Test
    fun qualifiedEnvironmentPropertiesAreDataButInvocationsAndReferencesAreNot() {
        for (name in listOf("environmentVariable", "environmentVariablesPrefixedBy", "getenv")) {
            val cfg = "def cfg = [$name: 'fixed']\n"
            for (read in listOf("println cfg.$name", "println cfg?.$name", "println cfg.'$name'",
                "println \"\${cfg.$name}\"", "def value = cfg.$name\nprintln value")) {
                assertFalse(NeoForgeToFabricProjectLayout.usesHostEnvironment(cfg + read), read)
            }
            for (lookup in listOf("providers.$name 'KEY'", "providers?.$name('KEY')",
                "System.'$name'('KEY')", "System.&$name", "System::$name")) {
                assertTrue(NeoForgeToFabricProjectLayout.usesHostEnvironment(cfg + lookup), lookup)
            }
        }
    }

    @Test
    fun hostEnvironmentReadsVetoEvenWhenVersionPropertiesArePresent() {
        for ((index, expression) in listOf(
            "version = System.getenv('PATH')",
            "version = (System.getenv('MISSING') ?: '1.0')",
            "version = providers.environmentVariable('PATH').get()",
            """version = "${'$'}{System.getenv('PATH')}"""",
            "def v = System /* gap */ . getenv('PATH')",
            "def reader = System::getenv",
            "def reader = System.&getenv",
        ).withIndex()) {
            val project = tempDir.resolve("host-$index")
            writeNeoForgeProject(project, emptyMap())
            val file = project.resolve(if (index == 4) "settings.gradle" else "build.gradle")
            file.writeText(expression + "\n")
            val before = snapshotProjectTree(project)
            val result = NeoForgeToFabricGradleBuildPass(testSdk()).apply(project)
            assertTrue(result.refusals.any { "Host environment" in it.reason })
            assertTrue(result.changes.isEmpty())
            assertEquals(before, snapshotProjectTree(project))
        }
        assertFalse(NeoForgeToFabricProjectLayout.usesHostEnvironment(
            "// System.getenv('ignored')\ndef example = 'System.getenv()'"))
    }

    @Test
    fun `evaluates source-backed Gradle version expression without guessing and fails closed when primaryModId is absent`() {
        val build = """
            plugins { id 'net.neoforged.moddev' version '1.0.14' }
            version = (System.getenv("MODPORTER_TEST_UNSET_ENV") ?: "0.0.0-local") + "-${'$'}{minecraft_version}"
            group = mod_group_id
        """.trimIndent()
        val resolved = NeoForgeToFabricProjectLayout.extractGradleVersionExpression(build, mapOf("minecraft_version" to "1.21.1"))
        assertNull(resolved)
        assertEquals("2.0-1.21.1", NeoForgeToFabricProjectLayout.extractGradleVersionExpression(
            "version = '2.0-' + project.minecraft_version", mapOf("minecraft_version" to "1.21.1")))
        assertNull(NeoForgeToFabricProjectLayout.extractGradleVersionExpression("version = computeDynamicVersion()", emptyMap()))

        // P1.01: Shared GradleDslParser handles braces inside strings/comments and nested blocks accurately
        val bracedBuild = """
            plugins { id 'net.neoforged.moddev' version '2.0.140' }
            def note = "unbalanced brace { inside string should not break top-level parsing"
            /* repositories { maven { url = 'https://commented-block.example.com/repo' } } */
            publishing {
                repositories { maven { url = 'https://publishing-only.example.com/repo' } }
                dependencies { implementation 'com.example:publishing-only:1.0.0' }
            }
            repositories {
                maven { url = uri('https://repo.example.org/maven') }
            }
            dependencies {
                compileOnly("com.example:shared-dsl-lib:${'$'}{lib_ver}")
            }
            ext {
                version = '9.9.9-nested'
                group = 'com.nested.ignored'
            }
            version = '2.3.4'
            group = 'com.example.dsl'
        """.trimIndent()
        val dslProj = tempDir.resolve("shared-gradle-dsl-proj")
        writeNeoForgeProject(dslProj, mapOf("com/example/dsl/Demo.java" to "package com.example.dsl; public class Demo {}"))
        dslProj.resolve("gradle.properties").writeText("mod_id=demo_mod\nlib_ver=1.2.3\n")
        dslProj.resolve("build.gradle").writeText(bracedBuild + "\n")
        val dslInfo = NeoForgeToFabricProjectLayout.inspect(dslProj)
        assertEquals("2.3.4", dslInfo.explicitBuildVersion)
        assertEquals("com.example.dsl", dslInfo.explicitBuildGroup)
        val dslRes = NeoForgeToFabricGradleBuildPass(testSdk()).apply(dslProj)
        assertTrue(dslRes.refusals.isEmpty(), "Unexpected refusals: ${dslRes.refusals}")
        val dslOut = dslProj.resolve("build.gradle").readText()
        assertTrue("maven { url = 'https://repo.example.org/maven' }" in dslOut, dslOut)
        assertTrue("compileOnly \"com.example:shared-dsl-lib:1.2.3\"" in dslOut, dslOut)
        assertFalse("commented-block.example.com" in dslOut, dslOut)
        assertFalse("publishing-only.example.com" in dslOut, dslOut)
        assertFalse("publishing-only:1.0.0" in dslOut, dslOut)

        val commentedOnlyProj = tempDir.resolve("commented-neoforge-proj")
        Files.createDirectories(commentedOnlyProj)
        commentedOnlyProj.resolve("build.gradle").writeText("// id 'net.neoforged.moddev'\nplugins { id 'java' }\n")
        assertFalse(NeoForgeToFabricProjectLayout.isNeoForgeProject(commentedOnlyProj))

        val noIdProj = tempDir.resolve("missing-modid-proj")
        Files.createDirectories(noIdProj.resolve("src/main/java/com/example/noid"))
        noIdProj.resolve("src/main/java/com/example/noid/Demo.java").writeText("package com.example.noid; public class Demo {}")
        val sdk = testSdk()
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(noIdProj)
        assertTrue(apiRes.refusals.any { it.reason.contains("Missing explicit modId") }, "Expected ApiPass missing modId refusal: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(noIdProj)
        assertTrue(resRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-missing-metadata" && it.reason.contains("Missing explicit modId") }, "Expected ResourcePass missing modId refusal: ${resRes.refusals}")
    }

    @Test
    fun `maps EnumDeclaration StringRepresentable overrides, 1-arg DeferredRegister lambdas, and refuses IBlockExtension onDestroyedByPlayer`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.util.StringRepresentable -> azk:
                java.lang.String getSerializedName() -> c
            net.minecraft.world.level.block.Block -> dft:
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	azk	net/minecraft/class_3542
            	m	()Ljava/lang/String;	c	method_15434
            c	dft	net/minecraft/class_2248
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_3542	net/minecraft/util/StringIdentifiable
            	m	()Ljava/lang/String;	method_15434	asString
            c	net/minecraft/class_2248	net/minecraft/block/Block
            """.trimIndent(),
        )
        val proj = tempDir.resolve("enum-and-iblockext")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoBlock.java" to """
                    package com.example.demo;
                    import net.minecraft.util.StringRepresentable;
                    import net.minecraft.world.level.block.Block;
                    import net.neoforged.neoforge.registries.DeferredBlock;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class DemoBlock extends Block {
                        public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("demo_mod");
                        public static final DeferredBlock<Block> DEMO = BLOCKS.register("demo", (id) -> new Block(null));
                        enum State implements StringRepresentable {
                            ON;
                            @Override
                            public String getSerializedName() { return "on"; }
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table)
        val mapRes = NeoForgeToFabricMappingsPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/DemoBlock.java").readText()
        assertTrue(out.contains("enum State implements StringIdentifiable"), out)
        assertTrue(out.contains("public String asString()"), out)
        assertTrue(out.contains("Registry.register(Registries.BLOCK, Identifier.of(\"demo_mod\", \"demo\"), new Block(null))"), out)

        val badProj = tempDir.resolve("bad-iblockext-mod")
        writeNeoForgeProject(
            badProj,
            mapOf(
                "com/example/demo/BadBlock.java" to """
                    package com.example.demo;
                    import net.minecraft.world.level.block.Block;
                    public class BadBlock extends Block {
                        @Override
                        public boolean onDestroyedByPlayer(Object s, Object l, Object p, Object pl, boolean h, Object f) { return false; }
                    }
                """.trimIndent(),
            )
        )
        val beforeBad = snapshotProjectTree(badProj)
        val badMapRes = NeoForgeToFabricMappingsPass(testSdk(table)).apply(badProj)
        assertTrue(
            badMapRes.refusals.any { it.ruleId == "neo2fabric.map.refuse-neoforge-extension" && it.reason.contains("onDestroyedByPlayer") },
            "Expected refusal for IBlockExtension.onDestroyedByPlayer: ${badMapRes.refusals}"
        )
        assertEquals(beforeBad, snapshotProjectTree(badProj), "Refused IBlockExtension must leave zero disk mutation")
    }

    @Test
    fun `maps RecordDeclaration accessors, Optional lambda args, SDK BuiltInRegistries lookup, and strips addListener gatherData`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.util.valueproviders.IntProvider -> bpb:
                int sample(net.minecraft.util.RandomSource) -> a
            net.minecraft.util.RandomSource -> ayw:
            net.minecraft.tags.TagKey -> awu:
            net.minecraft.world.level.block.Block -> dft:
            net.minecraft.world.level.block.state.BlockState -> dtd:
                boolean is(net.minecraft.world.level.block.Block) -> a
                boolean is(net.minecraft.tags.TagKey) -> a
            net.minecraft.core.Registry -> jq:
            net.minecraft.resources.ResourceKey -> akq:
            net.minecraft.core.registries.BuiltInRegistries -> lt:
                net.minecraft.core.Registry PLACEMENT_MODIFIER_TYPE -> Z
            net.minecraft.core.registries.Registries -> mn:
                net.minecraft.resources.ResourceKey PLACEMENT_MODIFIER_TYPE -> ax
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	bpb	net/minecraft/class_6017
            	m	(Layw;)I	a	method_35008
            c	ayw	net/minecraft/class_5819
            c	awu	net/minecraft/class_6862
            c	dft	net/minecraft/class_2248
            c	dtd	net/minecraft/class_2680
            	m	(Ldft;)Z	a	method_27852
            	m	(Lawu;)Z	a	method_26164
            c	jq	net/minecraft/class_2378
            c	akq	net/minecraft/class_5321
            c	lt	net/minecraft/class_7923
            	f	Ljq;	Z	field_41195
            c	mn	net/minecraft/class_7924
            	f	Lakq;	ax	field_41240
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_6017	net/minecraft/util/math/intprovider/IntProvider
            	m	(Lnet/minecraft/class_5819;)I	method_35008	get
            c	net/minecraft/class_5819	net/minecraft/util/math/random/Random
            c	net/minecraft/class_6862	net/minecraft/registry/tag/TagKey
            c	net/minecraft/class_2248	net/minecraft/block/Block
            c	net/minecraft/class_2680	net/minecraft/block/BlockState
            	m	(Lnet/minecraft/class_2248;)Z	method_27852	isOf
            	m	(Lnet/minecraft/class_6862;)Z	method_26164	isIn
            c	net/minecraft/class_7923	net/minecraft/registry/Registries
            	f	Lnet/minecraft/class_2378;	field_41195	PLACEMENT_MODIFIER_TYPE
            c	net/minecraft/class_7924	net/minecraft/registry/RegistryKeys
            	f	Lnet/minecraft/class_5321;	field_41240	PLACEMENT_MODIFIER_TYPE
            """.trimIndent(),
        )
        assertEquals("PLACEMENT_MODIFIER_TYPE", table.resolveBuiltInRegistryField("PLACEMENT_MODIFIER_TYPE"))

        val proj = tempDir.resolve("record-and-gatherdata")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoConfig.java" to """
                    package com.example.demo;
                    import java.util.Optional;
                    import net.minecraft.tags.TagKey;
                    import net.minecraft.util.valueproviders.IntProvider;
                    import net.minecraft.world.level.block.Block;
                    public record DemoConfig(IntProvider radius, Optional<IntProvider> height, TagKey<Block> anchor) {
                        public IntProvider fallbackRadius() { return radius; }
                    }
                """.trimIndent(),
                "com/example/demo/DemoFeature.java" to """
                    package com.example.demo;
                    import net.minecraft.util.RandomSource;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class DemoFeature {
                        public boolean run(DemoConfig cfg, BlockState st, RandomSource rnd) {
                            int r = cfg.radius().sample(rnd);
                            int r2 = cfg.fallbackRadius().sample(rnd);
                            int h = cfg.height().map(x -> x.sample(rnd)).orElse(r + r2);
                            return h > 0 && st.is(cfg.anchor());
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import com.example.demo.datagen.DemoBlockTags;
                    import net.minecraft.core.registries.Registries;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.data.event.GatherDataEvent;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    @Mod("demo_mod")
                    public class DemoMod {
                        public static final DeferredRegister<Object> MODS = DeferredRegister.create(Registries.PLACEMENT_MODIFIER_TYPE, "demo_mod");
                        public DemoMod(IEventBus bus) {
                            MODS.register(bus);
                            bus.addListener(this::gatherData);
                        }
                        private void gatherData(GatherDataEvent event) {
                            new DemoBlockTags();
                        }
                    }
                """.trimIndent(),
                "com/example/demo/datagen/DemoBlockTags.java" to """
                    package com.example.demo.datagen;
                    import net.neoforged.neoforge.common.data.BlockTagsProvider;
                    public class DemoBlockTags extends BlockTagsProvider {}
                """.trimIndent(),
            )
        )
        Files.createDirectories(proj.resolve("src/generated/resources/data/demo_mod/tags/block"))
        proj.resolve("src/generated/resources/data/demo_mod/tags/block/demo.json").writeText("{}")

        val sdk = testSdk(table)
        val mapRes = NeoForgeToFabricMappingsPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected map refusals: ${mapRes.refusals}")
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val featOut = proj.resolve("src/main/java/com/example/demo/DemoFeature.java").readText()
        assertTrue(featOut.contains("cfg.radius().get(rnd)"), featOut)
        assertTrue(featOut.contains("cfg.fallbackRadius().get(rnd)"), featOut)
        assertTrue(featOut.contains("x.get(rnd)"), featOut)
        assertTrue(featOut.contains("st.isIn(cfg.anchor())"), featOut)

        val modOut = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertFalse(modOut.contains("DemoBlockTags"), modOut)
        assertFalse(modOut.contains("gatherData"), modOut)
        assertFalse(proj.resolve("src/main/java/com/example/demo/datagen/DemoBlockTags.java").isRegularFile())
    }

    @Test
    fun `maps bare Mixin @Accessor and @Invoker to explicit Yarn targets, unwraps MethodReferenceExpr and Supplier in DeferredRegister, and strips unused MDK imports`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.client.gui.components.EditBox -> fiv:
                long focusedTime -> A
                boolean isEditable -> B
                void tick() -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	fiv	net/minecraft/class_342
            	f	J	A	field_2100
            	f	Z	B	field_2101
            	m	()V	a	method_1865
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_342	net/minecraft/client/gui/widget/TextFieldWidget
            	f	J	field_2100	lastSwitchFocusTime
            	f	Z	field_2101	editable
            	m	()V	method_1865	tickWidget
            """.trimIndent(),
        )
        val proj = tempDir.resolve("bare-accessor-and-mref")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/EditBoxAccessor.java" to """
                    package com.example.demo;
                    import net.minecraft.client.gui.components.EditBox;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    import org.spongepowered.asm.mixin.gen.Invoker;
                    @Mixin(EditBox.class)
                    public interface EditBoxAccessor {
                        @Accessor
                        long getFocusedTime();
                        @Accessor
                        boolean getIsEditable();
                        @Invoker
                        void callTick();
                    }
                """.trimIndent(),
                "com/example/demo/DemoRegs.java" to """
                    package com.example.demo;
                    import java.util.function.Supplier;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
                    import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
                    import net.neoforged.neoforge.registries.DeferredBlock;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class DemoRegs {
                        public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("demo_mod");
                        public static final DeferredBlock<Object> B1 = BLOCKS.register("b1", Object::new);
                        public static final DeferredBlock<Object> B2 = BLOCKS.register("b2", DemoRegs::makeObj);
                        public static Object makeObj() { return new Object(); }
                        public static Object regSup(Supplier<Object> s) { return BLOCKS.register("b3", s); }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table)
        val mapRes = NeoForgeToFabricMappingsPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected map refusals: ${mapRes.refusals}")
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val accOut = proj.resolve("src/main/java/com/example/demo/EditBoxAccessor.java").readText()
        assertTrue(accOut.contains("@Accessor(\"lastSwitchFocusTime\")"), accOut)
        assertTrue(accOut.contains("@Accessor(\"editable\")"), accOut)
        assertTrue(accOut.contains("@Invoker(\"tickWidget\")"), accOut)

        val regOut = proj.resolve("src/main/java/com/example/demo/DemoRegs.java").readText()
        assertTrue(regOut.contains("new Object()"), regOut)
        assertTrue(regOut.contains("DemoRegs.makeObj()"), regOut)
        assertTrue(regOut.contains("(s).get()"), regOut)
        assertFalse(regOut.contains("ModConfig"), regOut)
        assertFalse(regOut.contains("FMLCommonSetupEvent"), regOut)
        assertFalse(regOut.contains("BuildCreativeModeTabContentsEvent"), regOut)
    }

    @Test
    fun `writes SDK-diffed accesswidener only for referenced members, refuses conflicting pre-existing AW, and generates ModPorterConfigSpec save() and Unloading`() {
        val proj = tempDir.resolve("sdk-aw-and-save")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.fml.common.Mod;
                    @Mod("demo_mod")
                    public class DemoMod {
                        Object ref() { return "goalSelector"; }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk()
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        sdk.addAutoAccessWidenerEntry(proj, "accessible\tfield\tnet/minecraft/entity/mob/MobEntity\tgoalSelector\tLnet/minecraft/entity/ai/goal/GoalSelector;")
        sdk.addAutoAccessWidenerEntry(proj, "accessible\tfield\tnet/minecraft/entity/mob/MobEntity\tunreferencedSecretField\tI")
        assertTrue(NeoForgeToFabricApiPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricResourcePass(sdk).apply(proj).refusals.isEmpty())

        val awFile = proj.resolve("src/main/resources/demo_mod.accesswidener")
        assertTrue(awFile.isRegularFile(), "Expected generated accesswidener file")
        val awText = awFile.readText()
        assertTrue(awText.contains("accessible\tfield\tnet/minecraft/entity/mob/MobEntity\tgoalSelector"), awText)
        assertFalse(awText.contains("unreferencedSecretField"), "Must NOT widen unreferenced vanilla members: $awText")
        val bgOut = proj.resolve("build.gradle").readText()
        assertTrue(bgOut.contains("accessWidenerPath = file(\"src/main/resources/demo_mod.accesswidener\")"), bgOut)
        val fmjOut = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmjOut.contains("\"accessWidener\": \"demo_mod.accesswidener\""), fmjOut)

        // Negative test: conflicting pre-existing .accesswidener must refuse cleanly without clobbering
        val conflictProj = tempDir.resolve("sdk-aw-conflict")
        writeNeoForgeProject(
            conflictProj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.fml.common.Mod;
                    @Mod("demo_mod")
                    public class DemoMod { Object ref() { return "goalSelector"; } }
                """.trimIndent(),
            )
        )
        val existingAw = conflictProj.resolve("src/main/resources/demo_mod.accesswidener")
        existingAw.writeText("accessWidener\tv2\tnamed\naccessible\tclass\tnet/minecraft/block/Block\n")
        val sdk2 = testSdk()
        NeoForgeToFabricGradleBuildPass(sdk2).apply(conflictProj)
        sdk2.addAutoAccessWidenerEntry(conflictProj, "accessible\tfield\tnet/minecraft/entity/mob/MobEntity\tgoalSelector\tLnet/minecraft/entity/ai/goal/GoalSelector;")
        NeoForgeToFabricApiPass(sdk2).apply(conflictProj)
        val conflictRes = NeoForgeToFabricResourcePass(sdk2).apply(conflictProj)
        assertTrue(
            conflictRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-access-transformer" && it.reason.contains("conflicts") },
            "Expected pre-existing AW conflict refusal: ${conflictRes.refusals}"
        )
        assertTrue(existingAw.readText().contains("accessible\tclass\tnet/minecraft/block/Block"), "Must not overwrite conflicting AW")

        val cfgBridge = NeoForgeToFabricConfigBridgeGenerator.renderJava("com.example.demo")
        assertTrue(cfgBridge.contains("public void save()"), cfgBridge)
        assertTrue(cfgBridge.contains("class Unloading extends ModConfigEvent"), cfgBridge)
    }

    @Test
    fun `disambiguates PoseStack mulPose Quaternionf vs Matrix4f, converts helper register(IEventBus) networking, and bridges 1-arg typed addListener lambdas`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            com.mojang.blaze3d.vertex.PoseStack -> fbi:
                void mulPose(org.joml.Matrix4f) -> a
                void mulPose(org.joml.Quaternionf) -> a
            com.mojang.math.Axis -> a:
                org.joml.Quaternionf rotationDegrees(float) -> rotationDegrees
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	fbi	net/minecraft/class_4587
            	m	(Lorg/joml/Matrix4f;)V	a	method_34425
            	m	(Lorg/joml/Quaternionf;)V	a	method_22907
            c	a	net/minecraft/class_7833
            	m	(F)Lorg/joml/Quaternionf;	rotationDegrees	rotationDegrees
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_4587	net/minecraft/client/util/math/MatrixStack
            	m	(Lorg/joml/Matrix4f;)V	method_34425	multiplyPositionMatrix
            	m	(Lorg/joml/Quaternionf;)V	method_22907	multiply
            c	net/minecraft/class_7833	net/minecraft/util/math/RotationAxis
            	m	(F)Lorg/joml/Quaternionf;	rotationDegrees	rotationDegrees
            """.trimIndent(),
        )
        val proj = tempDir.resolve("mulpose-and-helper-net")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import com.mojang.math.Axis;
                    import org.joml.Matrix4f;
                    import org.joml.Quaternionf;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
                    @Mod("demo_mod")
                    public class DemoMod {
                        public DemoMod(IEventBus bus) {
                            DemoNet.register(bus);
                            bus.addListener((FMLCommonSetupEvent e) -> e.enqueueWork(DemoMod::onReady));
                        }
                        public static void onReady() {}
                        public static void render(PoseStack ps, Quaternionf q, Matrix4f m, Axis axis) {
                            ps.mulPose(q);
                            ps.mulPose(axis.rotationDegrees(90f));
                            ps.mulPose(m);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoNet.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    import net.neoforged.neoforge.network.registration.PayloadRegistrar;
                    public class DemoNet {
                        public static void register(IEventBus bus) {
                            bus.addListener(DemoNet::registerPayloads);
                        }
                        private static void registerPayloads(RegisterPayloadHandlersEvent event) {
                            PayloadRegistrar reg = event.registrar("demo_mod");
                            reg.playToServer(null, null, (p, ctx) -> {});
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table)
        assertTrue(NeoForgeToFabricMappingsPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val modOut = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertTrue(modOut.contains("ps.multiply(q)"), modOut)
        assertTrue(modOut.contains("ps.multiply(axis.rotationDegrees(90f))"), modOut)
        assertTrue(modOut.contains("ps.multiplyPositionMatrix(m)"), modOut)
        assertTrue(modOut.contains("DemoNet.register();"), modOut)
        assertTrue(modOut.contains("DemoMod.onReady();"), modOut)

        val netOut = proj.resolve("src/main/java/com/example/demo/DemoNet.java").readText()
        assertTrue(netOut.contains("public static void register()"), netOut)
        assertTrue(netOut.contains("ModPorterPayloadContext.registerPlayToServer"), netOut)
    }

    @Test
    fun `maps wildcard joml mulPose, anonymous subclass overrides, Mixin Overwrite, properties-only metadata, and generic IEventBus helper init with ConfigValue save`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            com.mojang.blaze3d.vertex.PoseStack -> fbi:
                void mulPose(org.joml.Matrix4f) -> a
                void mulPose(org.joml.Quaternionf) -> a
            net.minecraft.world.item.Item -> cul:
                void appendHoverText(net.minecraft.world.item.ItemStack,net.minecraft.world.item.Item${'$'}TooltipContext,java.util.List,net.minecraft.world.item.TooltipFlag) -> a
            net.minecraft.world.item.Item${'$'}TooltipContext -> cul${'$'}b:
            net.minecraft.world.item.ItemStack -> cuq:
            net.minecraft.world.item.TooltipFlag -> cwm:
            net.minecraft.world.entity.vehicle.Boat -> cov:
                void clampRotation(net.minecraft.world.entity.Entity) -> a
            net.minecraft.world.entity.Entity -> bsr:
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	fbi	net/minecraft/class_4587
            	m	(Lorg/joml/Matrix4f;)V	a	method_34425
            	m	(Lorg/joml/Quaternionf;)V	a	method_22907
            c	cul	net/minecraft/class_1792
            	m	(Lcuq;Lcul${'$'}b;Ljava/util/List;Lcwm;)V	a	method_7851
            c	cul${'$'}b	net/minecraft/class_1792${'$'}class_9635
            c	cuq	net/minecraft/class_1799
            c	cwm	net/minecraft/class_1836
            c	cov	net/minecraft/class_1690
            	m	(Lbsr;)V	a	method_7544
            c	bsr	net/minecraft/class_1297
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_4587	net/minecraft/client/util/math/MatrixStack
            	m	(Lorg/joml/Matrix4f;)V	method_34425	multiplyPositionMatrix
            	m	(Lorg/joml/Quaternionf;)V	method_22907	multiply
            c	net/minecraft/class_1792	net/minecraft/item/Item
            	m	(Lnet/minecraft/class_1799;Lnet/minecraft/class_1792${'$'}class_9635;Ljava/util/List;Lnet/minecraft/class_1836;)V	method_7851	appendTooltip
            c	net/minecraft/class_1792${'$'}class_9635	net/minecraft/item/Item${'$'}TooltipContext
            c	net/minecraft/class_1799	net/minecraft/item/ItemStack
            c	net/minecraft/class_1836	net/minecraft/item/tooltip/TooltipType
            c	net/minecraft/class_1690	net/minecraft/entity/vehicle/BoatEntity
            	m	(Lnet/minecraft/class_1297;)V	method_7544	clampPassengerYaw
            c	net/minecraft/class_1297	net/minecraft/entity/Entity
            """.trimIndent(),
        )
        val proj = tempDir.resolve("m7-wildcard-anon-overwrite-props")
        Files.createDirectories(proj.resolve("src/main/java/com/example/m7"))
        Files.createDirectories(proj.resolve("src/main/resources"))
        proj.resolve("build.gradle").writeText(
            """
            plugins { id 'net.neoforged.moddev' version '1.0.14' }
            """.trimIndent()
        )
        proj.resolve("gradle.properties").writeText(
            """
            mod_id=prop_only_mod
            mod_version=1.2.3
            mod_license=MIT
            mod_name=Prop Only Mod
            mod_authors=Alice, Bob
            mod_group_id=com.example.m7
            """.trimIndent()
        )
        proj.resolve("src/main/java/com/example/m7/M7Mod.java").writeText(
            """
            package com.example.m7;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.TooltipFlag;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.neoforge.common.ModConfigSpec;
            import org.joml.*;
            import java.util.List;
            @Mod("prop_only_mod")
            public class M7Mod {
                public static final ModConfigSpec.BooleanValue ENABLED = new ModConfigSpec.Builder().define("enabled", true);
                public M7Mod(IEventBus bus) {
                    M7ClientHelper.init(bus);
                    ENABLED.save();
                }
                public static void spin(PoseStack ps) {
                    Quaternionf rot = new Quaternionf();
                    ps.mulPose(rot);
                    ps.mulPose(new Quaternionf().rotateAxis(1.0f, 0, 1, 0));
                }
                public static Item makeItem() {
                    return new Item(null) {
                        @Override
                        public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Object> lines, TooltipFlag flag) {
                            super.appendHoverText(stack, ctx, lines, flag);
                        }
                    };
                }
            }
            """.trimIndent()
        )
        proj.resolve("src/main/java/com/example/m7/M7ClientHelper.java").writeText(
            """
            package com.example.m7;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.tick.ServerTickEvent;
            public class M7ClientHelper {
                public static void init(IEventBus modEventBus) {
                    modEventBus.addListener(M7ClientHelper::onSetup);
                    NeoForge.EVENT_BUS.addListener(M7ClientHelper::onTick);
                }
                private static void onSetup(FMLCommonSetupEvent e) {}
                private static void onTick(ServerTickEvent.Post e) {}
            }
            """.trimIndent()
        )
        proj.resolve("src/main/java/com/example/m7/M7BoatMixin.java").writeText(
            """
            package com.example.m7;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.vehicle.Boat;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Overwrite;
            @Mixin(Boat.class)
            public class M7BoatMixin {
                @Overwrite
                protected void clampRotation(Entity entity) {}
            }
            """.trimIndent()
        )
        val sdk = testSdk(table)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricMappingsPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected Resource refusals: ${resRes.refusals}")

        val modOut = proj.resolve("src/main/java/com/example/m7/M7Mod.java").readText()
        assertTrue(modOut.contains("ps.multiply(rot)"), modOut)
        assertTrue(modOut.contains("ps.multiply(new Quaternionf().rotateAxis(1.0f, 0, 1, 0))"), modOut)
        assertTrue(modOut.contains("public void appendTooltip("), modOut)
        assertTrue(modOut.contains("super.appendTooltip("), modOut)
        assertTrue(modOut.contains("M7ClientHelper.init();"), modOut)

        val helperOut = proj.resolve("src/main/java/com/example/m7/M7ClientHelper.java").readText()
        assertTrue(helperOut.contains("public static void init()"), helperOut)
        assertTrue(helperOut.contains("ServerTickEvents.END_SERVER_TICK.register"), helperOut)
        assertFalse(helperOut.contains("net.neoforged."), helperOut)

        val mixinOut = proj.resolve("src/main/java/com/example/m7/M7BoatMixin.java").readText()
        assertTrue(mixinOut.contains("protected void clampPassengerYaw("), mixinOut)

        val cfgOut = proj.resolve("src/main/java/com/example/m7/ModPorterConfigSpec.java").readText()
        assertTrue(cfgOut.contains("public void save()"), cfgOut)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"id\": \"prop_only_mod\""), fmj)
        assertTrue(fmj.contains("\"version\": \"1.2.3\""), fmj)
        assertTrue(fmj.contains("\"license\": \"MIT\""), fmj)
    }

    @Test
    fun `rewrites FMLEnvironment dist isClient and inline-FQN IPayloadContext or PacketDistributor while still failing closed on unsupported inline methods`() {
        val proj = tempDir.resolve("inline-fqn-net-and-dist")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoNetMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.loading.FMLEnvironment;
                    @Mod("demo_mod")
                    public class DemoNetMod {
                        public DemoNetMod(IEventBus bus) {
                            if (FMLEnvironment.dist.isClient()) {
                                System.out.println("client");
                            }
                            if (FMLEnvironment.dist.isDedicatedServer()) {
                                System.out.println("server");
                            }
                        }
                        public static void handle(Object p, net.neoforged.neoforge.network.handling.IPayloadContext ctx) {
                            ctx.enqueueWork(() -> net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(null, null));
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk()
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val out = proj.resolve("src/main/java/com/example/demo/DemoNetMod.java").readText()
        assertTrue(out.contains("FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT"), out)
        assertTrue(out.contains("FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER"), out)
        assertTrue(out.contains("ModPorterPayloadContext ctx"), out)
        assertTrue(out.contains("ModPorterPacketDistributor.sendToPlayer("), out)
        assertFalse(out.contains("net.neoforged."), out)

        // Negative fail-closed check: inline-FQN IPayloadContext with unsupported .connection() still refuses!
        val badProj = tempDir.resolve("inline-fqn-net-bad")
        writeNeoForgeProject(
            badProj,
            mapOf(
                "com/example/bad/BadNetMod.java" to """
                    package com.example.bad;
                    public class BadNetMod {
                        public static void handle(Object p, net.neoforged.neoforge.network.handling.IPayloadContext ctx) {
                            ctx.connection();
                        }
                    }
                """.trimIndent(),
            )
        )
        val badRes = NeoForgeToFabricApiPass(testSdk()).apply(badProj)
        assertTrue(
            badRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-networking" && it.reason.contains("connection") },
            "Expected fail-closed refusal for inline-FQN IPayloadContext.connection(): ${badRes.refusals}"
        )
    }

    @Test
    fun `stages cross-pass writes atomically and leaves zero disk mutation on downstream refusal`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.item.Item -> cul:
            net.minecraft.world.item.Item${'$'}Properties -> cul${'$'}a:
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	cul	net/minecraft/class_1792
            c	cul${'$'}a	net/minecraft/class_1792${'$'}class_1793
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1792	net/minecraft/item/Item
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            """.trimIndent(),
        )

        // 1. Downstream Pass 3 refusal (Data Attachment) must NOT leave Pass 1 build.gradle or Pass 2 Yarn edits on disk!
        val refProj = tempDir.resolve("atomic-pass3-refusal")
        writeNeoForgeProject(
            refProj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.neoforge.attachment.AttachmentType;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    public class DemoMod {
                        public static final ModConfigSpec.BooleanValue FLAG = new ModConfigSpec.Builder().define("flag", true);
                        public static Item.Properties props() { return new Item.Properties(); }
                        public static AttachmentType<Integer> ATT;
                    }
                """.trimIndent(),
            )
        )
        val beforeRefusal = snapshotProjectTree(refProj)
        val refSdk = testSdk(table, deferFlushToFinalPass = true)
        val p1 = NeoForgeToFabricGradleBuildPass(refSdk).apply(refProj)
        assertTrue(p1.refusals.isEmpty())
        assertEquals(beforeRefusal, snapshotProjectTree(refProj), "Pass 1 must not mutate disk before final pass")
        val p2 = NeoForgeToFabricMappingsPass(refSdk).apply(refProj)
        assertTrue(p2.refusals.isEmpty())
        assertEquals(beforeRefusal, snapshotProjectTree(refProj), "Pass 2 must not mutate disk before final pass")
        val p3 = NeoForgeToFabricApiPass(refSdk).apply(refProj)
        assertTrue(p3.refusals.any { it.ruleId == "neo2fabric.api.refuse-attachments" })
        val p4 = NeoForgeToFabricResourcePass(refSdk).apply(refProj)
        assertEquals(beforeRefusal, snapshotProjectTree(refProj), "Refused project must have ZERO disk mutation across all 4 passes (p4=${p4.refusals})")

        // 2. Downstream Pass 4 refusal (wildcard AT) must discard staged Pass 1-3 changes -> zero disk mutation!
        val ref4Proj = tempDir.resolve("atomic-pass4-refusal")
        writeNeoForgeProject(
            ref4Proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.fml.common.Mod;
                    @Mod("demo_mod")
                    public class DemoMod {}
                """.trimIndent(),
            ),
            accessTransformer = "public net.minecraft.world.item.Item *\n",
        )
        val beforeRef4 = snapshotProjectTree(ref4Proj)
        val ref4Sdk = testSdk(table, deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(ref4Sdk).apply(ref4Proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricMappingsPass(ref4Sdk).apply(ref4Proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(ref4Sdk).apply(ref4Proj).refusals.isEmpty())
        val r4 = NeoForgeToFabricResourcePass(ref4Sdk).apply(ref4Proj)
        assertTrue(r4.refusals.any { it.ruleId == "neo2fabric.res.refuse-access-transformer" })
        assertEquals(beforeRef4, snapshotProjectTree(ref4Proj), "Pass 4 refusal must leave ZERO disk mutation")

        // 3. Clean 4-pass pipeline flushes atomically ONLY at end of Pass 4
        val okProj = tempDir.resolve("atomic-clean-ok")
        writeNeoForgeProject(
            okProj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.fml.common.Mod;
                    @Mod("demo_mod")
                    public class DemoMod {
                        public static Item.Properties props() { return new Item.Properties(); }
                    }
                """.trimIndent(),
            )
        )
        val beforeOk = snapshotProjectTree(okProj)
        val okSdk = testSdk(table, deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(okSdk).apply(okProj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricMappingsPass(okSdk).apply(okProj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(okSdk).apply(okProj).refusals.isEmpty())
        assertEquals(beforeOk, snapshotProjectTree(okProj), "Passes 1-3 must remain staged until Pass 4 succeeds")
        val ok4 = NeoForgeToFabricResourcePass(okSdk).apply(okProj)
        assertTrue(ok4.refusals.isEmpty(), "Unexpected Pass 4 refusals: ${ok4.refusals}")
        assertTrue(okProj.resolve("src/main/resources/fabric.mod.json").isRegularFile())
        assertFalse(okProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").isRegularFile())
        val finalJava = okProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertTrue(finalJava.contains("implements ModInitializer"), finalJava)
        assertTrue(finalJava.contains("Item.Settings"), finalJava)
        assertTrue(okProj.resolve("build.gradle").readText().contains("net.fabricmc.fabric-loom-remap"))
    }

    @Test
    fun `fails closed on missing target SDK, Kotlin DSL scripts, malformed mods toml, and unresolved placeholders with zero disk mutation`() {
        // 1. Missing target SDK metadata -> [MISSING_TARGET_SDK] refusal in GradleBuildPass & ResourcePass (no guessed defaults!)
        val noSdkProj = tempDir.resolve("missing-target-sdk")
        writeNeoForgeProject(
            noSdkProj,
            mapOf("com/example/demo/DemoMod.java" to "package com.example.demo; public class DemoMod {}"),
        )
        val beforeNoSdk = snapshotProjectTree(noSdkProj)
        val emptySdk = NeoForgeToFabricSdkContext(sdkPair = null, deferFlushToFinalPass = true)
        val gbNoSdk = NeoForgeToFabricGradleBuildPass(emptySdk).apply(noSdkProj)
        assertTrue(
            gbNoSdk.refusals.any { it.ruleId == "neo2fabric.gradle.refuse-missing-target-sdk" && it.reason.contains("[MISSING_TARGET_SDK]") },
            "Expected missing target SDK refusal in GradleBuildPass: ${gbNoSdk.refusals}"
        )
        val resNoSdk = NeoForgeToFabricResourcePass(NeoForgeToFabricSdkContext(sdkPair = null)).apply(noSdkProj)
        assertTrue(
            resNoSdk.refusals.any { it.ruleId == "neo2fabric.res.refuse-missing-target-sdk" && it.reason.contains("[MISSING_TARGET_SDK]") },
            "Expected missing target SDK refusal in ResourcePass: ${resNoSdk.refusals}"
        )
        assertEquals(beforeNoSdk, snapshotProjectTree(noSdkProj))

        // 2. Kotlin DSL build scripts -> fail closed without deleting *.kts
        val ktsProj = tempDir.resolve("kotlin-dsl-mod")
        Files.createDirectories(ktsProj.resolve("src/main/java/com/example/kts"))
        ktsProj.resolve("build.gradle.kts").writeText("plugins { id(\"net.neoforged.moddev\") version \"2.0.140\" }\n")
        ktsProj.resolve("settings.gradle.kts").writeText("rootProject.name = \"kts_mod\"\n")
        ktsProj.resolve("gradle.properties").writeText("mod_id=kts_mod\nmod_version=1.0.0\nmod_group_id=com.example.kts\nmod_license=MIT\n")
        ktsProj.resolve("src/main/java/com/example/kts/KtsMod.java").writeText("package com.example.kts; public class KtsMod {}\n")
        val beforeKts = snapshotProjectTree(ktsProj)
        val ktsRes = NeoForgeToFabricGradleBuildPass(testSdk(deferFlushToFinalPass = true)).apply(ktsProj)
        assertTrue(
            ktsRes.refusals.any { it.ruleId == "neo2fabric.gradle.unsupported-build" && it.reason.contains("Kotlin DSL") },
            "Expected Kotlin DSL refusal: ${ktsRes.refusals}"
        )
        assertEquals(beforeKts, snapshotProjectTree(ktsProj), "Kotlin DSL scripts must NOT be deleted on refusal")

        // 3. Malformed neoforge.mods.toml present alongside gradle.properties -> MUST NOT fall back to gradle.properties or delete TOML!
        val badTomlProj = tempDir.resolve("malformed-toml-mod")
        Files.createDirectories(badTomlProj.resolve("src/main/resources/META-INF"))
        Files.createDirectories(badTomlProj.resolve("src/main/java/com/example/badtoml"))
        badTomlProj.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.140' }\n")
        badTomlProj.resolve("gradle.properties").writeText("mod_id=fallback_id\nmod_version=1.0.0\nmod_group_id=com.example.badtoml\nmod_license=MIT\n")
        badTomlProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText("license=\"MIT\"\n# broken: missing [[mods]] block!\n")
        badTomlProj.resolve("src/main/java/com/example/badtoml/BadTomlMod.java").writeText("package com.example.badtoml; public class BadTomlMod {}\n")
        val beforeBadToml = snapshotProjectTree(badTomlProj)
        val badTomlSdk = testSdk(deferFlushToFinalPass = true)
        val bt1 = NeoForgeToFabricGradleBuildPass(badTomlSdk).apply(badTomlProj)
        val bt3 = NeoForgeToFabricApiPass(badTomlSdk).apply(badTomlProj)
        val bt4 = NeoForgeToFabricResourcePass(badTomlSdk).apply(badTomlProj)
        assertTrue(bt1.refusals.any { it.reason.contains("[MALFORMED_SOURCE_METADATA]") }, "GradlePass should refuse malformed TOML: ${bt1.refusals}")
        assertTrue(bt3.refusals.any { it.reason.contains("[MALFORMED_SOURCE_METADATA]") }, "ApiPass should refuse malformed TOML: ${bt3.refusals}")
        assertTrue(bt4.refusals.any { it.reason.contains("[MALFORMED_SOURCE_METADATA]") }, "ResourcePass should refuse malformed TOML: ${bt4.refusals}")
        assertEquals(beforeBadToml, snapshotProjectTree(badTomlProj), "Malformed neoforge.mods.toml must remain untouched on disk")

        // 4. Unresolved ${...} placeholders in properties-only metadata -> fail closed, never leak into fabric.mod.json
        val phProj = tempDir.resolve("placeholder-leak-mod")
        Files.createDirectories(phProj.resolve("src/main/java/com/example/ph"))
        Files.createDirectories(phProj.resolve("src/main/resources"))
        phProj.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.140' }\n")
        phProj.resolve("gradle.properties").writeText("mod_id=ph_mod\nmod_version=\${unset_ver}\nmod_license=\${unset_lic}\nmod_group_id=com.example.ph\n")
        phProj.resolve("src/main/java/com/example/ph/PhMod.java").writeText("package com.example.ph; public class PhMod {}\n")
        val beforePh = snapshotProjectTree(phProj)
        val phRes = NeoForgeToFabricResourcePass(testSdk(deferFlushToFinalPass = true)).apply(phProj)
        assertTrue(phRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-missing-metadata" && it.reason.contains("version") }, "${phRes.refusals}")
        assertTrue(phRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-missing-metadata" && it.reason.contains("license") }, "${phRes.refusals}")
        assertEquals(beforePh, snapshotProjectTree(phProj), "Placeholder refusal must leave zero disk mutation")
    }

    @Test
    fun `bridges RegisterClientCommandsEvent, NeoForge EVENT_BUS register ClassExpr, and deduplicates SubscribeEvent on addListener target`() {
        val proj = tempDir.resolve("m8-client-cmd-class-reg-dedup")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.entity.player.PlayerEvent;
                    @Mod("demo_mod")
                    public class DemoMod {
                        public DemoMod(IEventBus bus) {
                            NeoForge.EVENT_BUS.addListener(this::onJoin);
                            NeoForge.EVENT_BUS.register(StaticHooks.class);
                        }
                        @SubscribeEvent
                        public void onJoin(PlayerEvent.PlayerLoggedInEvent event) {
                            System.out.println(event.getEntity());
                        }
                    }
                """.trimIndent(),
                "com/example/demo/StaticHooks.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.tick.ServerTickEvent;
                    public class StaticHooks {
                        @SubscribeEvent
                        public static void onTick(ServerTickEvent.Post e) {}
                    }
                """.trimIndent(),
                "com/example/demo/ClientCmds.java" to """
                    package com.example.demo;
                    import com.mojang.brigadier.CommandDispatcher;
                    import com.mojang.brigadier.context.CommandContext;
                    import net.minecraft.server.command.CommandManager;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
                    @EventBusSubscriber(modid = "demo_mod", value = Dist.CLIENT)
                    public class ClientCmds {
                        @SubscribeEvent
                        public static void onRegister(RegisterClientCommandsEvent event) {
                            CommandDispatcher<ServerCommandSource> d = event.getDispatcher();
                            d.register(CommandManager.literal("demo").executes(ClientCmds::run));
                        }
                        private static int run(CommandContext<ServerCommandSource> ctx) {
                            return 1;
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected Resource refusals: ${resRes.refusals}")

        val modOut = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertTrue(modOut.contains("ServerPlayConnectionEvents.JOIN.register"), modOut)
        assertTrue(modOut.contains("ServerTickEvents.END_SERVER_TICK.register(server -> StaticHooks.onTick(server))"), modOut)
        assertFalse(modOut.contains("@SubscribeEvent"), modOut)

        val cmdOut = proj.resolve("src/main/java/com/example/demo/ClientCmds.java").readText()
        assertTrue(cmdOut.contains("ClientCommandRegistrationCallback.EVENT.register"), cmdOut)
        assertTrue(cmdOut.contains("ClientCommandManager.literal(\"demo\")"), cmdOut)
        assertTrue(cmdOut.contains("CommandContext<FabricClientCommandSource>"), cmdOut)
        assertFalse(cmdOut.contains("net.neoforged."), cmdOut)

        // Negative fail-closed check: client command calling server-only getServer() refuses with zero disk mutation!
        val badProj = tempDir.resolve("m8-bad-client-cmd")
        writeNeoForgeProject(
            badProj,
            mapOf(
                "com/example/bad/BadCmds.java" to """
                    package com.example.bad;
                    import com.mojang.brigadier.context.CommandContext;
                    import net.minecraft.server.command.CommandManager;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
                    @EventBusSubscriber(modid = "demo_mod", value = Dist.CLIENT)
                    public class BadCmds {
                        @SubscribeEvent
                        public static void onRegister(RegisterClientCommandsEvent event) {
                            event.getDispatcher().register(CommandManager.literal("bad").executes(BadCmds::run));
                        }
                        private static int run(CommandContext<ServerCommandSource> ctx) {
                            ctx.getSource().getServer();
                            return 1;
                        }
                    }
                """.trimIndent(),
            )
        )
        val beforeBad = snapshotProjectTree(badProj)
        val badSdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(badSdk).apply(badProj).refusals.isEmpty())
        val badApi = NeoForgeToFabricApiPass(badSdk).apply(badProj)
        assertTrue(badApi.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("getServer") }, "${badApi.refusals}")
        NeoForgeToFabricResourcePass(badSdk).apply(badProj)
        assertEquals(beforeBad, snapshotProjectTree(badProj), "Bad client command refusal must leave zero disk mutation")
    }

    @Test
    fun `bridges neoforge add_features biome modifier, RegisterColorHandlersEvent, RegisterMenuScreensEvent, RegisterLayerDefinitions, PlayerChangedDimensionEvent, and PlayerRespawnEvent`() {
        val proj = tempDir.resolve("m8-rich-subsystems")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.client.event.EntityRenderersEvent;
                    import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                    import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
                    import net.neoforged.neoforge.event.entity.player.PlayerEvent;
                    @Mod("demo_mod")
                    public class DemoMod {
                        @SubscribeEvent
                        public void onDim(PlayerEvent.PlayerChangedDimensionEvent e) {
                            System.out.println(e.getEntity() + ":" + e.getFrom() + "->" + e.getTo());
                        }
                        @SubscribeEvent
                        public void onRespawn(PlayerEvent.PlayerRespawnEvent e) {
                            if (e.isEndConquered()) System.out.println(e.getEntity());
                        }
                        @EventBusSubscriber(modid = "demo_mod", value = Dist.CLIENT)
                        public static class Client {
                            @SubscribeEvent
                            public static void onColors(RegisterColorHandlersEvent.Block e) {
                                e.register(null, (Object) null);
                            }
                            @SubscribeEvent
                            public static void onItemColors(RegisterColorHandlersEvent.Item e) {
                                e.register(null, (Object) null);
                            }
                            @SubscribeEvent
                            public static void onScreens(RegisterMenuScreensEvent e) {
                                e.register(null, null);
                            }
                            @SubscribeEvent
                            public static void onLayers(EntityRenderersEvent.RegisterLayerDefinitions e) {
                                e.registerLayerDefinition(null, () -> null);
                            }
                        }
                    }
                """.trimIndent(),
            )
        )
        val bmDir = proj.resolve("src/main/resources/data/demo_mod/neoforge/biome_modifier")
        Files.createDirectories(bmDir)
        bmDir.resolve("add_pebbles.json").writeText(
            """{"type":"neoforge:add_features","biomes":{"type":"neoforge:any"},"features":"demo_mod:pebble_patch","step":"vegetal_decoration"}"""
        )

        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected Resource refusals: ${resRes.refusals}")

        val javaOut = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertTrue(javaOut.contains("ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register"), javaOut)
        assertTrue(javaOut.contains("_mpOrigin.getRegistryKey()"), javaOut)
        assertTrue(javaOut.contains("ServerPlayerEvents.AFTER_RESPAWN.register"), javaOut)
        assertTrue(javaOut.contains("ColorProviderRegistry.BLOCK.register"), javaOut)
        assertTrue(javaOut.contains("ColorProviderRegistry.ITEM.register"), javaOut)
        assertTrue(javaOut.contains("HandledScreens.register"), javaOut)
        assertTrue(javaOut.contains("EntityModelLayerRegistry.registerModelLayer"), javaOut)
        assertFalse(javaOut.contains("net.neoforged."), javaOut)

        val bmOut = proj.resolve("src/main/java/com/example/demo/ModPorterBiomeModifiers.java").readText()
        assertTrue(bmOut.contains("BiomeModifications.addFeature(BiomeSelectors.all(), GenerationStep.Feature.VEGETAL_DECORATION"), bmOut)
        assertTrue(bmOut.contains("Identifier.of(\"demo_mod\", \"pebble_patch\")"), bmOut)
        assertFalse(bmDir.resolve("add_pebbles.json").isRegularFile())
    }

    @Test
    fun `normalizes Fabric SemVer underscore, wraps Supplier DeferredRegister helpers and holder lists, maps negated instanceof guards and connection send CustomPacketPayload`() {
        assertEquals("1.21.1+1.0.0", NeoForgeToFabricProjectLayout.normalizeFabricSemver("1.21.1_1.0.0"))
        assertEquals("5.0.0+1.21.1", NeoForgeToFabricProjectLayout.normalizeFabricSemver("5.0.0+1.21.1"))

        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.server.level.ServerLevel -> aqu:
                java.util.List players() -> w
            net.minecraft.server.level.ServerPlayer -> aqv:
                net.minecraft.server.network.ServerGamePacketListenerImpl connection -> c
            net.minecraft.server.network.ServerGamePacketListenerImpl -> arv:
                void send(net.minecraft.network.protocol.Packet) -> b
            net.minecraft.network.protocol.Packet -> zg:
            net.minecraft.network.protocol.common.custom.CustomPacketPayload -> aaj:
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	aqu	net/minecraft/class_3218
            	m	()Ljava/util/List;	w	method_18456
            c	aqv	net/minecraft/class_3222
            	f	Larv;	c	field_13987
            c	arv	net/minecraft/class_3244
            	m	(Lzg;)V	b	method_14364
            c	zg	net/minecraft/class_2596
            c	aaj	net/minecraft/class_8710
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_3218	net/minecraft/server/world/ServerWorld
            	m	()Ljava/util/List;	method_18456	getPlayers
            c	net/minecraft/class_3222	net/minecraft/server/network/ServerPlayerEntity
            	f	Lnet/minecraft/class_3244;	field_13987	networkHandler
            c	net/minecraft/class_3244	net/minecraft/server/network/ServerPlayNetworkHandler
            	m	(Lnet/minecraft/class_2596;)V	method_14364	sendPacket
            c	net/minecraft/class_2596	net/minecraft/network/packet/Packet
            c	net/minecraft/class_8710	net/minecraft/network/packet/CustomPayload
            """.trimIndent(),
        )
        val proj = tempDir.resolve("m8-neg-guard-supplier-payload")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/MyPayload.java" to """
                    package com.example.demo;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    public record MyPayload() implements CustomPacketPayload {
                        public static final MyPayload INSTANCE = new MyPayload();
                    }
                """.trimIndent(),
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import java.util.List;
                    import java.util.function.Supplier;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.neoforged.neoforge.registries.DeferredBlock;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class DemoMod {
                        public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("demo_mod");
                        public static final DeferredBlock<Object> ONE = BLOCKS.register("one", () -> new Object());
                        public static final List<Supplier<Object>> ALL = List.of(ONE);
                        public static final Supplier<Object> TWO = regSup("two");
                        private static Supplier<Object> regSup(String name) {
                            return BLOCKS.register(name, () -> new Object());
                        }
                        public static void check(Object rawLevel, ServerPlayer player) {
                            if (!(rawLevel instanceof ServerLevel level)) return;
                            System.out.println(level.players());
                            player.connection.send(MyPayload.INSTANCE);
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table, deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricMappingsPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected Resource refusals: ${resRes.refusals}")

        val out = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertTrue(out.contains("level.getPlayers()"), out)
        assertTrue(out.contains("player.networkHandler.sendPacket(new CustomPayloadS2CPacket(MyPayload.INSTANCE))"), out)
        assertTrue(out.contains("List.of(() -> ONE)"), out)
        assertTrue(out.contains("var _mpReg = Registry.register("), out)
        assertTrue(out.contains("return () -> _mpReg;"), out)
    }

    @Test
    fun `rewrites NeoForge 3-arg BlockState getSoundType to getSoundGroup while preserving unrelated types`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.level.block.state.BlockState -> dtd:
            net.minecraft.world.level.block.SoundType -> dsy:
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	dtd	net/minecraft/class_2680
            c	dsy	net/minecraft/class_2498
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2680	net/minecraft/block/BlockState
            c	net/minecraft/class_2498	net/minecraft/sound/BlockSoundGroup
            """.trimIndent(),
        )
        val proj = tempDir.resolve("m8-blockstate-sound-type")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoSound.java" to """
                    package com.example.demo;
                    import net.minecraft.world.level.block.SoundType;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class DemoSound {
                        static class CustomHolder {
                            Object getSoundType(Object a, Object b, Object c) { return null; }
                        }
                        public static SoundType fromState(BlockState state, Object level, Object pos, Object entity) {
                            return state.getSoundType(level, pos, entity);
                        }
                        public static Object fromCustom(CustomHolder holder, Object a, Object b, Object c) {
                            return holder.getSoundType(a, b, c);
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(table, deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val mapRes = NeoForgeToFabricMappingsPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mappings refusals: ${mapRes.refusals}")
        assertTrue(NeoForgeToFabricApiPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricResourcePass(sdk).apply(proj).refusals.isEmpty())

        val out = proj.resolve("src/main/java/com/example/demo/DemoSound.java").readText()
        assertTrue(out.contains("return state.getSoundGroup();"), out)
        assertTrue(out.contains("return holder.getSoundType(a, b, c);"), out)
    }

    @Test
    fun `migrates lossless neoforge conditions to fabric load_conditions and refuses unsupported conditions with zero disk mutation`() {
        val posProj = tempDir.resolve("m8-cond-pos")
        writeNeoForgeProject(posProj, mapOf("com/example/demo/DemoMod.java" to "package com.example.demo; public class DemoMod {}"))
        val recipeDir = posProj.resolve("src/main/resources/data/demo_mod/recipe")
        Files.createDirectories(recipeDir)
        val recipeFile = recipeDir.resolve("compat.json")
        recipeFile.writeText(
            """
            {
              "neoforge:conditions": [
                { "type": "neoforge:mod_loaded", "modid": "create" },
                { "type": "neoforge:not", "value": { "type": "neoforge:item_exists", "item": "minecraft:stick" } }
              ],
              "type": "create:crushing"
            }
            """.trimIndent()
        )
        val posSdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(posSdk).apply(posProj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(posSdk).apply(posProj).refusals.isEmpty())
        val posRes = NeoForgeToFabricResourcePass(posSdk).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), "Unexpected refusals: ${posRes.refusals}")
        val outJson = recipeFile.readText()
        assertFalse(outJson.contains("neoforge:conditions"), outJson)
        assertTrue(outJson.contains("\"fabric:load_conditions\""), outJson)
        assertTrue(outJson.contains("\"fabric:all_mods_loaded\""), outJson)
        assertTrue(outJson.contains("\"create\""), outJson)
        assertTrue(outJson.contains("\"fabric:registry_contains\""), outJson)

        val negProj = tempDir.resolve("m8-cond-neg")
        writeNeoForgeProject(negProj, mapOf("com/example/demo/DemoMod.java" to "package com.example.demo; public class DemoMod {}"))
        val negDir = negProj.resolve("src/main/resources/data/demo_mod/recipe")
        Files.createDirectories(negDir)
        val negFile = negDir.resolve("custom.json")
        val origNegText = """{"neoforge:conditions":[{"type":"custom:unknown_cond"}],"type":"minecraft:crafting_shapeless"}"""
        negFile.writeText(origNegText)
        val negSdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(negSdk).apply(negProj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(negSdk).apply(negProj).refusals.isEmpty())
        val negRes = NeoForgeToFabricResourcePass(negSdk).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "neo2fabric.res.refuse-resource-conditions" }, "Expected refusal: ${negRes.refusals}")
        assertEquals(origNegText, negFile.readText(), "Refused project must not mutate recipe JSON on disk")
        assertFalse(negProj.resolve("src/main/resources/fabric.mod.json").isRegularFile(), "Refused project must not flush fabric.mod.json")
    }

    @Test
    fun `migrates wildcard fml import, 2-arg IEventBus ModContainer helpers, nested FMLClientSetupEvent listeners, and DeferredRegister init helpers`() {
        val proj = tempDir.resolve("m9-bus-helpers-and-wildcard-fml")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/BlockReg.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class BlockReg {
                        public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("demo_mod");
                        public static void init(IEventBus bus) {
                            BLOCKS.register(bus);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
                    import net.neoforged.neoforge.client.event.ClientTickEvent;
                    import net.neoforged.neoforge.common.NeoForge;
                    public class DemoClient {
                        public static long ticks = 0;
                        public static void registerHandlers(IEventBus modBus, ModContainer modContainer) {
                            modBus.addListener(DemoClient::clientSetup);
                        }
                        private static void clientSetup(final FMLClientSetupEvent event) {
                            NeoForge.EVENT_BUS.addListener(DemoClient::tick);
                        }
                        public static void tick(ClientTickEvent.Post event) {
                            ticks++;
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.*;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.loading.FMLEnvironment;
                    @Mod("demo_mod")
                    public class DemoMod {
                        public DemoMod(IEventBus modBus, ModContainer modContainer) {
                            if (FMLEnvironment.dist == Dist.CLIENT) DemoClient.registerHandlers(modBus, modContainer);
                            addRegistries(modBus);
                        }
                        private void addRegistries(final IEventBus bus) {
                            BlockReg.init(bus);
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected Resource refusals: ${resRes.refusals}")

        val modOut = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        val clientOut = proj.resolve("src/main/java/com/example/demo/DemoClient.java").readText()
        val regOut = proj.resolve("src/main/java/com/example/demo/BlockReg.java").readText()
        assertFalse(modOut.contains("net.neoforged."), modOut)
        assertTrue(modOut.contains("DemoClient.registerHandlers();"), modOut)
        assertTrue(modOut.contains("addRegistries();"), modOut)
        assertTrue(modOut.contains("BlockReg.init();"), modOut)
        assertFalse(clientOut.contains("net.neoforged."), clientOut)
        assertTrue(clientOut.contains("public static void registerHandlers()"), clientOut)
        assertTrue(clientOut.contains("ClientTickEvents.END_CLIENT_TICK.register(client -> tick(client));"), clientOut)
        assertTrue(regOut.contains("public static void init()"), regOut)
    }

    @Test
    fun `migrates creative tab guard clauses and helper methods, RegisterGuiLayersEvent registerAboveAll, and BlockEvent BreakEvent with fail-closed refusals`() {
        val posProj = tempDir.resolve("m9-creative-gui-break-pos")
        writeNeoForgeProject(
            posProj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
                    import net.neoforged.neoforge.event.level.BlockEvent;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    @Mod("demo_mod")
                    public class DemoMod {
                        public DemoMod(IEventBus bus) {
                            bus.addListener(this::onTabGuard);
                            bus.addListener(this::onTabHelper);
                            bus.addListener(this::onGuiLayers);
                            NeoForge.EVENT_BUS.register(this);
                        }
                        public void onTabGuard(BuildCreativeModeTabContentsEvent event) {
                            var tab = event.getTabKey();
                            if (tab != null) return;
                            event.accept(null);
                        }
                        public void onTabHelper(BuildCreativeModeTabContentsEvent event) {
                            if (event.getTabKey() == null) {
                                addEntry(event, null);
                            }
                        }
                        private void addEntry(BuildCreativeModeTabContentsEvent event, DeferredItem<Object> item) {
                            event.insertAfter(null, item.get(), CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS);
                        }
                        public void onGuiLayers(RegisterGuiLayersEvent event) {
                            event.registerAboveAll(null, (ctx, delta) -> {});
                        }
                        @SubscribeEvent
                        public void onBreak(BlockEvent.BreakEvent event) {
                            if (event.getPos() == null) {
                                event.setCanceled(true);
                                return;
                            }
                            System.out.println(event.getPlayer());
                        }
                    }
                """.trimIndent(),
            )
        )
        val posSdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(posSdk).apply(posProj).refusals.isEmpty())
        val posApi = NeoForgeToFabricApiPass(posSdk).apply(posProj)
        assertTrue(posApi.refusals.isEmpty(), "Unexpected API refusals: ${posApi.refusals}")
        val posRes = NeoForgeToFabricResourcePass(posSdk).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), "Unexpected Resource refusals: ${posRes.refusals}")
        val out = posProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertFalse(out.contains("net.neoforged."), out)
        assertTrue(out.contains("ItemGroupEvents.modifyEntriesEvent("), out)
        assertTrue(out.contains("private void addEntry(FabricItemGroupEntries event, Object item)"), out)
        assertTrue(out.contains("event.addAfter(null, item);"), out)
        assertTrue(out.contains("HudRenderCallback.EVENT.register("), out)
        assertTrue(out.contains("PlayerBlockBreakEvents.BEFORE.register("), out)
        assertTrue(out.contains("_mpCanceled[0] = true;"), out)
        assertTrue(out.contains("return !_mpCanceled[0];"), out)
        assertFalse(out.contains("return false;"), out)
        assertTrue(out.contains("HudRenderCallback.EVENT.register(_mpLayer::render)"), out)

        // Negative: RegisterGuiLayersEvent.registerAbove (relative ordering) must fail closed with zero disk mutation!
        val negProj = tempDir.resolve("m9-gui-layer-neg")
        val origJava = """
            package com.example.demo;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
            @Mod("demo_mod")
            public class DemoMod {
                public DemoMod(IEventBus bus) { bus.addListener(this::onGui); }
                public void onGui(RegisterGuiLayersEvent e) { e.registerAbove(null, null, null); }
            }
        """.trimIndent()
        writeNeoForgeProject(negProj, mapOf("com/example/demo/DemoMod.java" to origJava))
        val negSdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(negSdk).apply(negProj).refusals.isEmpty())
        val negApi = NeoForgeToFabricApiPass(negSdk).apply(negProj)
        assertTrue(negApi.refusals.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, "Expected refusal: ${negApi.refusals}")
        NeoForgeToFabricResourcePass(negSdk).apply(negProj)
        assertEquals(origJava, negProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(), "Zero disk mutation on refused GUI layer ordering")
    }

    @Test
    fun `splits DirectionalPayloadHandler into side-safe client supplier and server handler and strips dead unused neoforge imports only`() {
        val posProj = tempDir.resolve("m9-directional-and-dead-import-pos")
        writeNeoForgeProject(
            posProj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    import net.neoforged.neoforge.network.registration.PayloadRegistrar;
                    @EventBusSubscriber(modid = "demo_mod")
                    public class DemoMod {
                        @SubscribeEvent
                        static void onNet(RegisterPayloadHandlersEvent event) {
                            PayloadRegistrar registrar = event.registrar("1").optional();
                            registrar.playBidirectional(null, null, new DirectionalPayloadHandler<>(DemoMod::handleClient, DemoMod::handleServer));
                        }
                        static void handleClient(Object pkt, IPayloadContext ctx) {}
                        static void handleServer(Object pkt, IPayloadContext ctx) {}
                    }
                """.trimIndent(),
            )
        )
        val posSdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(posSdk).apply(posProj).refusals.isEmpty())
        val posApi = NeoForgeToFabricApiPass(posSdk).apply(posProj)
        assertTrue(posApi.refusals.isEmpty(), "Unexpected API refusals: ${posApi.refusals}")
        val posRes = NeoForgeToFabricResourcePass(posSdk).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), "Unexpected Resource refusals: ${posRes.refusals}")
        val out = posProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertFalse(out.contains("net.neoforged."), out)
        assertTrue(out.contains("ModPorterPayloadContext.registerPlayBidirectional(null, null, () -> DemoMod::handleClient, DemoMod::handleServer);"), out)
        val ctxOut = posProj.resolve("src/main/java/com/example/demo/ModPorterPayloadContext.java").readText()
        assertTrue(ctxOut.contains("Supplier<Handler<T>> clientHandlerSupplier"), ctxOut)

        // Negative: a USED unsupported neoforge import is never stripped and still refuses with zero disk mutation
        val negProj = tempDir.resolve("m9-used-unsupported-import-neg")
        val origNeg = """
            package com.example.demo;
            import net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent;
            public class DemoMod {
                public static Class<?> ref() { return CanPlayerSleepEvent.class; }
            }
        """.trimIndent()
        writeNeoForgeProject(negProj, mapOf("com/example/demo/DemoMod.java" to origNeg))
        val negSdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(negSdk).apply(negProj).refusals.isEmpty())
        NeoForgeToFabricApiPass(negSdk).apply(negProj)
        val negRes = NeoForgeToFabricResourcePass(negSdk).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "neo2fabric.res.validate-clean-imports" }, "Expected refusal: ${negRes.refusals}")
        assertEquals(origNeg, negProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText())
    }

    @Test
    fun `strips stale NeoForge refmap from mixin configs and provides 3-arg define and List-path defineListAllowEmpty overloads`() {
        val cfgJava = NeoForgeToFabricConfigBridgeGenerator.renderJava("com.example.demo")
        assertTrue(cfgJava.contains("define(String path, T defaultValue, Predicate<Object> validator)"), cfgJava)
        assertTrue(cfgJava.contains("defineListAllowEmpty(List<String> path, Supplier<List<? extends T>> defaultSupplier, Predicate<Object> elementValidator)"), cfgJava)

        val proj = tempDir.resolve("m9-mixin-refmap-strip")
        writeNeoForgeProject(proj, mapOf("com/example/demo/DemoMod.java" to "package com.example.demo; public class DemoMod {}"))
        val mixinCfg = proj.resolve("src/main/resources/demo_mod.mixins.json")
        mixinCfg.writeText(
            """
            {
              "required": true,
              "package": "com.example.demo.mixin",
              "compatibilityLevel": "JAVA_17",
              "refmap": "stale_neoforge.refmap.json",
              "mixins": []
            }
            """.trimIndent()
        )
        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(sdk).apply(proj).refusals.isEmpty())
        val res = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val outMixin = mixinCfg.readText()
        assertTrue(outMixin.contains("\"JAVA_21\""), outMixin)
        assertFalse(outMixin.contains("stale_neoforge.refmap.json"), outMixin)
        assertFalse(outMixin.contains("\"refmap\""), outMixin)
    }

    @Test
    fun `disambiguates overloaded Mojang method references via Optional and BuiltInRegistries element type and strips BlockModelProvider datagen`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.level.block.state.BlockState -> dtd:
                boolean is(net.minecraft.world.level.block.Block) -> a
                boolean is(net.minecraft.tags.TagKey) -> a
            net.minecraft.world.level.block.Block -> dfy:
            net.minecraft.tags.TagKey -> awu:
            net.minecraft.core.registries.BuiltInRegistries -> lt:
                net.minecraft.core.DefaultedRegistry BLOCK -> e
            net.minecraft.core.Registry -> jz:
                java.util.Optional getOptional(net.minecraft.resources.ResourceLocation) -> b
            net.minecraft.resources.ResourceLocation -> akr:
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	dtd	net/minecraft/class_2680
            	m	(Ldfy;)Z	a	method_27852
            	m	(Lawu;)Z	a	method_26164
            c	dfy	net/minecraft/class_2248
            c	awu	net/minecraft/class_6862
            c	lt	net/minecraft/class_7923
            	f	Ljz;	e	field_41175
            c	jz	net/minecraft/class_2378
            	m	(Lakr;)Ljava/util/Optional;	b	method_17966
            c	akr	net/minecraft/class_2960
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2680	net/minecraft/block/BlockState
            	m	(Lnet/minecraft/class_2248;)Z	method_27852	isOf
            	m	(Lnet/minecraft/class_6862;)Z	method_26164	isIn
            c	net/minecraft/class_2248	net/minecraft/block/Block
            c	net/minecraft/class_6862	net/minecraft/registry/tag/TagKey
            c	net/minecraft/class_7923	net/minecraft/registry/Registries
            	f	Lnet/minecraft/class_2378;	field_41175	BLOCK
            c	net/minecraft/class_2378	net/minecraft/registry/Registry
            	m	(Lnet/minecraft/class_2960;)Ljava/util/Optional;	method_17966	getOrEmpty
            c	net/minecraft/class_2960	net/minecraft/util/Identifier
            """.trimIndent(),
        )
        val proj = tempDir.resolve("m9-methodref-overload-and-datagen")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoCheck.java" to """
                    package com.example.demo;
                    import java.util.Optional;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.tags.TagKey;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class DemoCheck {
                        public static boolean checkBlock(BlockState state, ResourceLocation id) {
                            return BuiltInRegistries.BLOCK.getOptional(id).filter(state::is).isPresent();
                        }
                        public static boolean checkTag(BlockState state, Optional<TagKey<Block>> tagOpt) {
                            return tagOpt.filter(state::is).isPresent();
                        }
                    }
                """.trimIndent(),
                "com/example/demo/datagen/MyBlockModels.java" to """
                    package com.example.demo.datagen;
                    import net.neoforged.neoforge.client.model.generators.BlockModelProvider;
                    public class MyBlockModels extends BlockModelProvider {
                        public MyBlockModels() { super(null, null, null); }
                        protected void registerModels() {}
                    }
                """.trimIndent(),
            )
        )
        // Pregenerated asset proves datagen is build-time-only
        val genAsset = proj.resolve("src/main/resources/assets/demo_mod/models/block/test.json")
        Files.createDirectories(genAsset.parent)
        genAsset.writeText("{}")

        val sdk = testSdk(table, deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val mapRes = NeoForgeToFabricMappingsPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mappings refusals: ${mapRes.refusals}")
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected Resource refusals: ${resRes.refusals}")

        val out = proj.resolve("src/main/java/com/example/demo/DemoCheck.java").readText()
        assertTrue(out.contains("filter(state::isOf)"), out)
        assertTrue(out.contains("filter(state::isIn)"), out)
        assertFalse(proj.resolve("src/main/java/com/example/demo/datagen/MyBlockModels.java").isRegularFile())
    }

    @Test
    fun `unwraps nested-generic DeferredHolder cleanly and fails closed with zero disk mutation on wildcard DeferredHolder iteration`() {
        // Positive: nested generic inside DeferredHolder<R, CustomHolder<String, Integer>> splits on top-level comma
        val posProj = tempDir.resolve("m9-nested-generic-deferred-holder")
        writeNeoForgeProject(
            posProj,
            mapOf(
                "com/example/demo/NestedHolderHelper.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.registries.DeferredHolder;
                    import java.util.Map;
                    public class NestedHolderHelper {
                        public static Map<String, Integer> unwrap(DeferredHolder<Map<String, Object>, Map<String, Integer>> holder) {
                            return holder.get();
                        }
                    }
                """.trimIndent(),
            )
        )
        val posSdk = testSdk(itemStackMappings(), deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(posSdk).apply(posProj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricMappingsPass(posSdk).apply(posProj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(posSdk).apply(posProj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricResourcePass(posSdk).apply(posProj).refusals.isEmpty())
        val posOut = posProj.resolve("src/main/java/com/example/demo/NestedHolderHelper.java").readText()
        assertTrue(posOut.contains("unwrap(Map<String, Integer> holder)"), posOut)
        assertTrue(posOut.contains("return holder;"), posOut)

        // Negative: wildcard DeferredHolder<Item, ? extends Item> in for-each must NOT crash JavaParser;
        // must fail closed with explicit refusal and zero disk mutations!
        val negProj = tempDir.resolve("m9-wildcard-deferred-holder-refusal")
        writeNeoForgeProject(
            negProj,
            mapOf(
                "com/example/demo/WildcardIter.java" to """
                    package com.example.demo;
                    import java.util.Collection;
                    import net.neoforged.neoforge.registries.DeferredHolder;
                    public class WildcardIter {
                        public static void scan(Collection<DeferredHolder<Object, ? extends Object>> entries) {
                            for (DeferredHolder<Object, ? extends Object> holder : entries) {
                                System.out.println(holder.get());
                            }
                        }
                    }
                """.trimIndent(),
            )
        )
        val beforeSnap = snapshotProjectTree(negProj)
        val negSdk = testSdk(itemStackMappings(), deferFlushToFinalPass = true)
        val refusals = buildList {
            addAll(NeoForgeToFabricGradleBuildPass(negSdk).apply(negProj).refusals)
            addAll(NeoForgeToFabricMappingsPass(negSdk).apply(negProj).refusals)
            addAll(NeoForgeToFabricApiPass(negSdk).apply(negProj).refusals)
            addAll(NeoForgeToFabricResourcePass(negSdk).apply(negProj).refusals)
        }
        assertTrue(refusals.any { it.ruleId == "neo2fabric.res.validate-clean-imports" }, "Expected explicit refusal without JavaParser crash, got: $refusals")
        assertEquals(beforeSnap, snapshotProjectTree(negProj), "Atomic staging must preserve zero disk mutations on wildcard DeferredHolder refusal")
    }

    @Test
    fun compiledCallbacksPreserveLayerEvaluationAndFinalCancellation() {
        checkCompiledCallbacks("bus.addListener(this::layers); NeoForge.EVENT_BUS.register(this);", "@SubscribeEvent")
    }

    @Test
    fun explicitClassTokensPreserveBothCompiledCallbacks() {
        checkCompiledCallbacks(
            """
                bus.addListener(RegisterGuiLayersEvent.class, this::layers);
                NeoForge.EVENT_BUS.addListener(BlockEvent.BreakEvent.class, this::onBreak);
            """.trimIndent(),
            "",
        )
    }

    private fun checkCompiledCallbacks(registrations: String, subscription: String) {
        val project = tempDir.resolve("compiled-events")
        val demo = "com/example/demo/DemoMod.java"
        writeNeoForgeProject(project, mapOf(demo to """
            package com.example.demo;
            import net.neoforged.bus.api.IEventBus;
            ${if (subscription.isNotEmpty()) "import net.neoforged.bus.api.SubscribeEvent;" else ""}
            import net.neoforged.fml.common.Mod;
            import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.level.BlockEvent;
            import net.minecraft.client.gui.LayeredDrawer;
            import net.minecraft.util.Identifier;
            @Mod("demo_mod")
            public class DemoMod {
                public static String trace = "";
                public static int mode;
                public DemoMod(IEventBus bus) {
                    $registrations
                }
                private Identifier id(String name) {
                    trace += "i";
                    return mode == 2 ? null : Identifier.of("demo_mod", mode == 1 ? "same" : name);
                }
                private LayeredDrawer.Layer create() {
                    trace += "c";
                    return (ctx, tick) -> trace += "r";
                }
                public void layers(RegisterGuiLayersEvent event) {
                    event.registerAboveAll(id("object"), create());
                    event.registerAboveAll(id("lambda"), (ctx, tick) -> trace += "l");
                    event.registerAboveAll(id("method"), this::draw);
                }
                private void draw(Object ctx, Object tick) { trace += "m"; }
                private boolean shouldCancel() { trace += "s"; return true; }
                $subscription
                public void onBreak(BlockEvent.BreakEvent event) {
                    if (event.isCanceled()) throw new AssertionError();
                    if (event.getLevel() instanceof net.minecraft.world.World world) trace += "w";
                    if (mode == 0) return;
                    try {
                        event.setCanceled(shouldCancel());
                        if (event.isCanceled()) trace += "x";
                        if (mode == 1) return;
                        event.setCanceled(false);
                    } finally {
                        trace += "f";
                        if (mode == 3) event.setCanceled(true);
                    }
                    trace += "z";
                }
            }
        """.trimIndent()))
        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
        val api = NeoForgeToFabricApiPass(sdk).apply(project)
        assertTrue(api.refusals.isEmpty(), api.refusals.toString())
        val res = NeoForgeToFabricResourcePass(sdk).apply(project)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val converted = project.resolve("src/main/java").resolve(demo)
        // Compile the entire output with narrow signatures, then exercise the registered callbacks.
        val definitions = mapOf(
            "net.fabricmc.api.ModInitializer" to "public interface ModInitializer { void onInitialize(); }",
            "net.fabricmc.api.EnvType" to "public enum EnvType { CLIENT, SERVER }",
            "net.fabricmc.loader.api.FabricLoader" to """
                import net.fabricmc.api.EnvType;
                public class FabricLoader {
                    public static EnvType side = EnvType.SERVER;
                    public static FabricLoader getInstance() { return new FabricLoader(); }
                    public EnvType getEnvironmentType() { return side; }
                }
            """,
            "net.minecraft.world.WorldAccess" to "public interface WorldAccess {}",
            "net.minecraft.world.World" to "public class World implements WorldAccess {}",
            "net.minecraft.entity.player.PlayerEntity" to "public class PlayerEntity {}",
            "net.minecraft.util.math.BlockPos" to "public class BlockPos {}",
            "net.minecraft.block.BlockState" to "public class BlockState {}",
            "net.minecraft.block.entity.BlockEntity" to "public class BlockEntity {}",
            "net.minecraft.util.Identifier" to """
                public record Identifier(String ns, String path) {
                    public static Identifier of(String ns, String path) { return new Identifier(ns, path); }
                }
            """,
            "net.minecraft.client.gui.LayeredDrawer" to """
                public class LayeredDrawer { public interface Layer { void render(Object context, Object counter); } }
            """,
            "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback" to """
                public interface HudRenderCallback {
                    void onHudRender(Object context, Object counter);
                    ListenerList EVENT = new ListenerList();
                    class ListenerList extends java.util.ArrayList<HudRenderCallback> {
                        public void register(HudRenderCallback callback) { add(callback); }
                    }
                }
            """,
            "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents" to """
                public class PlayerBlockBreakEvents {
                    public interface Before {
                        boolean beforeBlockBreak(net.minecraft.world.World w, net.minecraft.entity.player.PlayerEntity p,
                            net.minecraft.util.math.BlockPos pos, net.minecraft.block.BlockState state, net.minecraft.block.entity.BlockEntity be);
                    }
                    public static Before handler;
                    public static final PlayerBlockBreakEvents BEFORE = new PlayerBlockBreakEvents();
                    public void register(Before b) { handler = b; }
                }
            """,
            "com.example.demo.Check" to """
                import static com.example.demo.DemoMod.*;
                import static net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT;
                import static net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.handler;
                public class Check {
                    public static void run() {
                        DemoMod demo = new DemoMod();
                        demo.onInitialize();
                        if (!trace.isEmpty() || !EVENT.isEmpty() || handler == null) throw new AssertionError("server");
                        net.fabricmc.loader.api.FabricLoader.side = net.fabricmc.api.EnvType.CLIENT;
                        demo.onInitialize();
                        if (!trace.equals("icii") || EVENT.size() != 3) throw new AssertionError(trace);
                        for (int i = 0; i < 2; i++) EVENT.forEach(callback -> callback.onHudRender(null, null));
                        if (!trace.equals("iciirlmrlm")) throw new AssertionError(trace);
                        String[] expected = {"w", "wsxf", "wsxfz", "wsxfz"};
                        for (mode = 0; mode < 4; mode++) {
                            trace = "";
                            boolean allow = handler.beforeBlockBreak(new net.minecraft.world.World(), null, null, null, null);
                            if (allow != (mode == 0 || mode == 2) || !trace.equals(expected[mode])) {
                                throw new AssertionError(mode + " " + trace + " " + allow);
                            }
                        }
                        mode = 1;
                        try { demo.layers(); throw new AssertionError("duplicate"); }
                        catch (IllegalArgumentException expectedDuplicate) {}
                        mode = 2;
                        trace = "";
                        try { demo.layers(); throw new AssertionError("null"); }
                        catch (NullPointerException expectedNull) {}
                        if (!trace.equals("ic")) throw new AssertionError(trace);
                    }
                }
            """,
        )
        val sources = definitions.map { (name, source) ->
            val file = tempDir.resolve(name.substringAfterLast('.') + ".java")
            file.writeText("package " + name.substringBeforeLast('.') + ";\n" + source)
            file.toString()
        } + converted.toString()
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        val errors = java.io.ByteArrayOutputStream()
        val code = compiler.run(null, null, errors, "-proc:none", "-d", tempDir.toString(), *sources.toTypedArray())
        assertEquals(0, code, "$errors\n" + converted.readText())
        java.net.URLClassLoader(arrayOf(tempDir.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use {
            it.loadClass("com.example.demo.Check").getMethod("run").invoke(null)
        }
    }

    @Test
    fun commandCallbacksRejectShadowedOwnersAndNameCapture() {
        for ((index, scenario) in listOf(
            "foreign.RegisterCommandsEvent" to "var dispatcher = event.getDispatcher();",
            "net.neoforged.neoforge.event.RegisterCommandsEvent" to "var _mpDispatcher = event.getDispatcher();",
            "net.neoforged.neoforge.event.RegisterCommandsEvent" to "consume(_mpRegistryAccess);",
        ).withIndex()) {
            val (owner, statement) = scenario
            val project = tempDir.resolve("unsafe-commands-$index")
            writeNeoForgeProject(project, mapOf("com/example/demo/DemoMod.java" to """
                package com.example.demo;
                import net.neoforged.bus.api.SubscribeEvent;
                import net.neoforged.fml.common.Mod;
                import $owner;
                @Mod("demo_mod")
                public class DemoMod {
                    private Object _mpRegistryAccess;
                    private void consume(Object value) {}
                    @SubscribeEvent
                    public void commands(RegisterCommandsEvent event) { $statement }
                }
            """.trimIndent()))
            val before = snapshotProjectTree(project)
            val sdk = testSdk(deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val refused = NeoForgeToFabricApiPass(sdk).apply(project).refusals
            assertTrue(refused.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, "$scenario: $refused")
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    @Test
    fun inaccessibleNestedClientSubscriberUsesOuterMethodWithoutWidening() {
        val project = tempDir.resolve("nested-client")
        val file = "com/example/demo/Demo.java"
        writeNeoForgeProject(project, mapOf(file to nestedClientSource()))
        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
        val api = NeoForgeToFabricApiPass(sdk).apply(project)
        assertTrue(api.refusals.isEmpty(), api.refusals.toString())
        assertTrue(NeoForgeToFabricResourcePass(sdk).apply(project).refusals.isEmpty())
        val java = project.resolve("src/main/java").resolve(file).readText()
        assertTrue(java.contains("static class Hooks {"), java)
        assertFalse(java.contains("public static class Hooks"), java)
        assertTrue(java.contains("public static void modPorterRegisterHooks()"), java)
        assertTrue(java.contains("Hooks.setup();"), java)
        assertTrue(java.contains("Hooks.screens();"), java)
        assertTrue(java.contains("System.out.println(42);"), java)
        val metadata = project.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(metadata.substringAfter("\"client\"").contains("\"com.example.demo.Demo::modPorterRegisterHooks\""), metadata)
        assertFalse(metadata.contains("Demo\$Hooks"), metadata)
    }

    @Test
    fun refusesUnprovenNestedClientBridgesAtomically() {
        val original = nestedClientSource()
        for ((index, source) in listOf(
            original.replace("static class Hooks", "class Hooks"),
            original.replace("static void setup", "void setup"),
            original.replace("Dist.CLIENT", "Dist.DEDICATED_SERVER"),
            original.replace("@Mod(Demo.ID)", "@Mod(\"other\")"),
            original.replace("Demo.ID, bus", "\"other\", bus"),
            original.replace("net.neoforged.fml.event.lifecycle", "other"),
            original.replace("class Demo {", "class Demo { static int modPorterRegisterHooks;"),
            original.replace("class Demo {", "class Demo { void modPorterRegisterHooks(int i) {}"),
            original.replace("class Hooks {", "class Hooks { private Hooks() {}"),
            original.replace("class Hooks {", "class Hooks { void setup() {}"),
        ).withIndex()) {
            val project = tempDir.resolve("bad-client-$index")
            writeNeoForgeProject(project, mapOf("com/example/demo/Demo.java" to source))
            val before = snapshotProjectTree(project)
            val sdk = testSdk(deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val refused = NeoForgeToFabricApiPass(sdk).apply(project).refusals
            assertTrue(refused.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, "$source: $refused")
            NeoForgeToFabricResourcePass(sdk).apply(project)
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    private fun nestedClientSource() = """
        package com.example.demo;
        import net.neoforged.api.distmarker.Dist;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.fml.common.Mod;
        import net.neoforged.fml.common.EventBusSubscriber;
        import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
        import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
        @Mod(Demo.ID)
        public class Demo {
            public static final String ID = "demo_mod";
            @EventBusSubscriber(modid = Demo.ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
            static class Hooks {
                @SubscribeEvent static void setup(FMLClientSetupEvent e) { System.out.println(42); }
                @SubscribeEvent public static void screens(RegisterMenuScreensEvent e) {}
            }
        }
    """.trimIndent()

    @Test
    fun staticSubscribersKeepTheirPrivateConstructorAndUseAMethodEntrypoint() {
        checkStaticSubscriber("private", subscriberSource(), "private Events()")
    }

    @Test
    fun staticSubscribersNeverRunThrowingPublicConstructors() {
        checkStaticSubscriber("public", subscriberSource().replace("private Events()", "public Events()"), "public Events()")
    }

    @Test
    fun staticSubscribersNeverRunInstanceInitializers() {
        val source = subscriberSource().replace("private Events() {", "{ if (System.nanoTime() != 0) ")
        checkStaticSubscriber("implicit", source, "System.nanoTime()")
    }

    @Test
    fun configSubscribersRequireOwnedStaticListenersBeforePublishing() {
        val source = """
            package demo;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.fml.event.config.ModConfigEvent;
            import net.neoforged.neoforge.common.ModConfigSpec;
            @EventBusSubscriber(modid = "demo_mod", bus = EventBusSubscriber.Bus.MOD)
            public class Events {
                public Events() { throw new AssertionError(); }
                static final ModConfigSpec SPEC = new ModConfigSpec.Builder().build();
                @SubscribeEvent static void load(final ModConfigEvent event) {}
            }
        """.trimIndent()
        for ((i, input) in listOf(
            source,
            source.replace("static void load", "void load"),
            source.replace("net.neoforged.fml.event.config.ModConfigEvent", "foreign.ModConfigEvent"),
            source.replace("@SubscribeEvent", "static void load(int i) {} @SubscribeEvent"),
        ).withIndex()) {
            val project = tempDir.resolve("config-owner-$i")
            writeNeoForgeProject(project, mapOf("demo/Events.java" to input))
            val before = snapshotProjectTree(project)
            val sdk = testSdk(deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val api = NeoForgeToFabricApiPass(sdk).apply(project)
            if (i == 0) {
                assertTrue(api.refusals.isEmpty(), api.refusals.toString())
                assertEquals(setOf("demo.Events::modPorterRegisterEvents"), sdk.mainEntrypoints(project))
            }
            val res = NeoForgeToFabricResourcePass(sdk).apply(project)
            if (i == 0) {
                assertTrue(res.refusals.isEmpty(), res.refusals.toString())
                val out = project.resolve("src/main/java/demo/Events.java").readText()
                assertTrue("public static void modPorterRegisterEvents()" in out, out)
                assertTrue("ModPorterConfigSpec.addLoadingListener(Events::load);" in out, out)
                val fmj = project.resolve("src/main/resources/fabric.mod.json").readText()
                val main = Json.parseToJsonElement(fmj).jsonObject.getValue("entrypoints")
                    .jsonObject.getValue("main").jsonArray
                assertTrue(JsonPrimitive("demo.Events::modPorterRegisterEvents") in main, fmj)
                assertTrue(sdk.mainEntrypoints(project).isEmpty())
            } else {
                assertTrue(api.refusals.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, input)
                assertEquals(before, snapshotProjectTree(project))
            }
        }
    }

    private fun checkStaticSubscriber(name: String, source: String, preserved: String) {
        val project = tempDir.resolve("static-subscriber-$name")
        val file = "com/example/demo/Events.java"
        writeNeoForgeProject(project, mapOf(file to source))
        val sdk = testSdk(deferFlushToFinalPass = true)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
        val api = NeoForgeToFabricApiPass(sdk).apply(project)
        assertTrue(api.refusals.isEmpty(), api.refusals.toString())
        val res = NeoForgeToFabricResourcePass(sdk).apply(project)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val java = project.resolve("src/main/java").resolve(file).readText()
        assertTrue(java.contains(preserved), java)
        assertTrue(java.contains("throw new AssertionError()"), java)
        assertTrue(java.contains("public static void modPorterRegisterEvents()"), java)
        assertTrue(java.contains("UseEntityCallback.EVENT.register("), java)
        assertFalse(java.contains("implements ModInitializer"), java)
        val metadata = project.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(metadata.contains("\"com.example.demo.Events::modPorterRegisterEvents\""), metadata)
        assertFalse(metadata.contains("\"com.example.demo.Events\""), metadata)
    }

    @Test
    fun refusesUnsafeStaticEntrypointsWithoutWrites() {
        for ((index, source) in listOf(
            subscriberSource("static int modPorterRegisterEvents;"),
            subscriberSource("static int modPorterRegisterEvents;").replace("private Events()", "public Events()"),
            subscriberSource("static void modPorterRegisterEvents(int arg) {}"),
            subscriberSource().replace("static void interact", "void interact"),
            subscriberSource().replace("public final class", "final class"),
            subscriberSource().replace("modid = \"demo_mod\"", "value = { Dist.CLIENT }"),
            subscriberSource().replace("net.neoforged.bus.api.SubscribeEvent", "foreign.SubscribeEvent"),
        ).withIndex()) {
            val project = tempDir.resolve("unsafe-subscriber-$index")
            writeNeoForgeProject(project, mapOf("com/example/demo/Events.java" to source))
            val before = snapshotProjectTree(project)
            val sdk = testSdk(deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val refused = NeoForgeToFabricApiPass(sdk).apply(project).refusals
            assertTrue(refused.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, "$source: $refused")
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    private fun subscriberSource(member: String = "") = """
        package com.example.demo;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.fml.common.EventBusSubscriber;
        import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
        @EventBusSubscriber(modid = "demo_mod")
        public final class Events {
            private Events() { throw new AssertionError(); }
            @SubscribeEvent
            public static void interact(PlayerInteractEvent.EntityInteract event) { event.setCanceled(true); }
            $member
        }
    """.trimIndent()

    @Test
    fun refusesAmbiguousClassTokenListenersAtomically() {
        val gameBus = "NeoForge.EVENT_BUS"
        val breakType = "BlockEvent.BreakEvent"
        for ((index, scenario) in listOf(
            Triple("bus", breakType, ""),
            Triple(gameBus, "RegisterGuiLayersEvent", ""),
            Triple(gameBus, "other.BlockEvent.BreakEvent", ""),
            Triple(gameBus, breakType, "void handle(Object other) {}"),
            Triple(gameBus, breakType, "static final Object NeoForge = null;"),
        ).withIndex()) {
            val (bus, token, extra) = scenario
            val project = tempDir.resolve("class-token-$index")
            writeNeoForgeProject(project, mapOf("com/example/demo/DemoMod.java" to """
                package com.example.demo;
                import net.neoforged.bus.api.IEventBus;
                import net.neoforged.fml.common.Mod;
                import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
                import net.neoforged.neoforge.common.NeoForge;
                import net.neoforged.neoforge.event.level.BlockEvent;
                @Mod("demo_mod")
                public class DemoMod {
                    public DemoMod(IEventBus bus) { $bus.addListener($token.class, this::handle); }
                    void handle(BlockEvent.BreakEvent e) { e.setCanceled(true); }
                    $extra
                }
            """.trimIndent()))
            val before = snapshotProjectTree(project)
            val sdk = testSdk(deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val refused = NeoForgeToFabricApiPass(sdk).apply(project).refusals
            assertTrue(refused.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, "$scenario: $refused")
            assertEquals(before, snapshotProjectTree(project))
        }
    }

    @Test
    fun refusesEscapingBreakEventsAndCallbackNameCaptureWithoutWrites() {
        val native = "net.neoforged.neoforge.event.level.BlockEvent"
        for ((index, scenario) in listOf(
            native to "Runnable later = () -> e.setCanceled(true);",
            native to "boolean _mpCanceled = false; e.setCanceled(_mpCanceled);",
            native to "System.out.println(e);",
            "other.library.BlockEvent" to "e.setCanceled(true);",
        ).withIndex()) {
            val (owner, statement) = scenario
            val project = tempDir.resolve("unsupported-break-$index")
            writeNeoForgeProject(project, mapOf("com/example/demo/DemoMod.java" to """
                package com.example.demo;
                import net.neoforged.bus.api.SubscribeEvent;
                import net.neoforged.fml.common.Mod;
                import net.neoforged.neoforge.common.NeoForge;
                import $owner;
                @Mod("demo_mod")
                public class DemoMod {
                    public DemoMod() { NeoForge.EVENT_BUS.register(this); }
                    @SubscribeEvent
                    public void handle(BlockEvent.BreakEvent e) { $statement }
                }
            """.trimIndent()))
            val before = snapshotProjectTree(project)
            val sdk = testSdk(deferFlushToFinalPass = true)
            assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(project).refusals.isEmpty())
            val refused = NeoForgeToFabricApiPass(sdk).apply(project).refusals
            assertTrue(refused.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" }, "$statement: $refused")
            assertEquals(before, snapshotProjectTree(project))
        }
    }

}

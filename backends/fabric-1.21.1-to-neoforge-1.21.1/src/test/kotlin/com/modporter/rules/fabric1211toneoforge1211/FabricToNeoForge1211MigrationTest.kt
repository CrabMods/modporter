package com.modporter.rules.fabric1211toneoforge1211

import com.modporter.registry.SdkPair
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FabricToNeoForge1211MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeJar(path: Path, entries: Map<String, String>) {
        Files.createDirectories(path.parent)
        JarOutputStream(Files.newOutputStream(path)).use { jos ->
            for ((name, text) in entries) {
                jos.putNextEntry(JarEntry(name))
                jos.write(text.toByteArray(UTF_8))
                jos.closeEntry()
            }
        }
    }

    private fun createSyntheticSdkLock(root: Path): SdkPair {
        val jars = root.resolve("sdk/jars")
        Files.createDirectories(jars)

        val interTiny = """
            tiny	2	0	official	intermediary
            c	akr	net/minecraft/class_2960
            	m	(Ljava/lang/String;Ljava/lang/String;)Lakr;	a	method_60655
            	m	()Ljava/lang/String;	b	method_12836
            	f	Ljava/lang/String;	d	field_13353
            c	aym	net/minecraft/class_3532
            	m	(D)I	a	method_15357
        """.trimIndent() + "\n"

        val yarnTiny = """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2960	net/minecraft/util/Identifier
            	m	(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/class_2960;	method_60655	of
            	m	()Ljava/lang/String;	method_12836	getNamespace
            	f	Ljava/lang/String;	field_13353	namespace
            c	net/minecraft/class_3532	net/minecraft/util/math/MathHelper
            	m	(D)I	method_15357	floor
        """.trimIndent() + "\n"

        val mojangTxt = """
            # synthetic Mojang ProGuard mappings
            net.minecraft.resources.ResourceLocation -> akr:
                java.lang.String namespace -> d
                1:2:net.minecraft.resources.ResourceLocation fromNamespaceAndPath(java.lang.String,java.lang.String) -> a
                3:4:java.lang.String getNamespace() -> b
            net.minecraft.util.Mth -> aym:
                1:2:int floor(double) -> a
        """.trimIndent() + "\n"

        val interJar = jars.resolve("intermediary-1.21.1-v2.jar")
        val yarnJar = jars.resolve("yarn-1.21.1+build.3-v2.jar")
        val mojangFile = jars.resolve("mojang-client-mappings-1.21.1.txt")
        val srcMcJar = jars.resolve("minecraft-1.21.1-yarn.jar")
        val dstMcJar = jars.resolve("minecraft-1.21.1-neoforge.jar")

        writeJar(interJar, mapOf("mappings/mappings.tiny" to interTiny))
        writeJar(yarnJar, mapOf("mappings/mappings.tiny" to yarnTiny))
        mojangFile.writeText(mojangTxt, UTF_8)
        writeJar(srcMcJar, mapOf("META-INF/fabric-source.marker" to "fabric@1.21.1"))
        writeJar(dstMcJar, mapOf("META-INF/neoforge-target.marker" to "neoforge@1.21.1"))

        fun sha256Hex(p: Path): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(Files.readAllBytes(p)))
        }
        val lockFile = jars.parent.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.21.1-to-neoforge-1.21.1",
              "source": {"path": "jars/minecraft-1.21.1-yarn.jar", "sha256": "${sha256Hex(srcMcJar)}"},
              "target": {"path": "jars/minecraft-1.21.1-neoforge.jar", "sha256": "${sha256Hex(dstMcJar)}"},
              "sourceClasspath": [
                {"path": "jars/intermediary-1.21.1-v2.jar", "sha256": "${sha256Hex(interJar)}"},
                {"path": "jars/yarn-1.21.1+build.3-v2.jar", "sha256": "${sha256Hex(yarnJar)}"}
              ],
              "targetClasspath": []
            }
            """.trimIndent(),
            UTF_8
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-neoforge-1.21.1")!!
        val migCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        return SdkPair.resolve(lockFile, migCtx)!!
    }

    private fun writeFabricProject(
        root: Path,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        fabricModJson: String = """
            {
              "schemaVersion": 1,
              "id": "demo",
              "version": "${'$'}{mod_version}",
              "name": "Demo Mod",
              "description": "Test Fabric mod",
              "authors": ["Tester"],
              "license": "MIT",
              "entrypoints": {
                "main": ["com.example.demo.DemoMod"],
                "client": ["com.example.demo.DemoClient"]
              },
              "mixins": ["demo.mixins.json"],
              "depends": { "fabricloader": ">=0.18.4", "minecraft": "1.21.1" }
            }
        """.trimIndent(),
        javaFiles: Map<String, String>,
    ) {
        Files.createDirectories(root.resolve("src/main/resources"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.7.0-bin.zip\n" +
                "distributionSha256Sum=84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae\n",
            UTF_8
        )
        root.resolve("settings.gradle").writeText("rootProject.name = 'demo'\n", UTF_8)
        root.resolve("gradle.properties").writeText(
            "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\nmod_version=1.2.3\nmaven_group=com.example.demo\narchives_base_name=demo\n",
            UTF_8
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom-remap' version '1.18.2'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappingsLine
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
            }
            """.trimIndent() + "\n",
            UTF_8
        )
        root.resolve("src/main/resources/fabric.mod.json").writeText(fabricModJson, UTF_8)
        root.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":true,"package":"com.example.demo.mixin","compatibilityLevel":"JAVA_21","mixins":[]}""",
            UTF_8
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body, UTF_8)
        }
    }

    @Test
    fun `joins tiny and proguard mappings accurately`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val ctx = FabricToNeoForge1211SdkContext(sdkPair)
        assertTrue(ctx.mappings.loaded)
        assertEquals("net.minecraft.resources.ResourceLocation", ctx.mappings.resolveClass("net.minecraft.util.Identifier"))
        assertEquals("net.minecraft.util.Mth", ctx.mappings.resolveClass("net.minecraft.util.math.MathHelper"))
        assertEquals("fromNamespaceAndPath", ctx.mappings.resolveMethod("net.minecraft.util.Identifier", "of"))
        assertEquals("getNamespace", ctx.mappings.resolveMethod("net.minecraft.util.Identifier", "getNamespace"))
        assertEquals("floor", ctx.mappings.resolveMethod("net.minecraft.util.math.MathHelper", "floor"))
        assertEquals("namespace", ctx.mappings.resolveField("net.minecraft.util.Identifier", "namespace"))
    }

    @Test
    fun `migrates yarn fabric project to neoforge preserving comments and unrelated symbols`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("proj")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.loader.api.FabricLoader;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.MathHelper;
                    // Keep Identifier and MathHelper comment intact
                    public class DemoMod implements ModInitializer {
                        public static final Identifier ID = Identifier.of("demo", "test");
                        public int userHelper(double x) {
                            String literal = "Identifier MathHelper FabricLoader";
                            return literal.length() + MathHelper.floor(x);
                        }
                        @Override
                        public void onInitialize() {
                            boolean loaded = FabricLoader.getInstance().isModLoaded("jei");
                            java.nio.file.Path cfg = FabricLoader.getInstance().getConfigDir();
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    public class DemoClient implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {}
                    }
                """.trimIndent(),
            )
        )

        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val gradleRes = FabricToNeoForge1211GradlePass(sdk).apply(proj)
        assertTrue(gradleRes.refusals.isEmpty(), "Unexpected Gradle refusals: ${gradleRes.refusals}")

        val demoJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(demoJava.contains("import net.minecraft.resources.ResourceLocation;"))
        assertTrue(demoJava.contains("import net.minecraft.util.Mth;"))
        assertTrue(demoJava.contains("public static final ResourceLocation ID"))
        assertTrue(demoJava.contains("Mth.floor(x)"))
        assertTrue(demoJava.contains("@Mod(\"demo\")"))
        assertTrue(demoJava.contains("ModList.get().isLoaded(\"jei\")"))
        assertTrue(demoJava.contains("FMLPaths.CONFIGDIR.get()"))
        // Comments and string literals must remain untouched!
        assertTrue(demoJava.contains("// Keep Identifier and MathHelper comment intact"))
        assertTrue(demoJava.contains("\"Identifier MathHelper FabricLoader\""))

        val clientJava = proj.resolve("src/main/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("@Mod(value = \"demo\", dist = Dist.CLIENT)"))

        val toml = proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText(UTF_8)
        assertTrue(toml.contains("modId=\"demo\""))
        assertTrue(toml.contains("version=\"1.2.3\""))
        assertTrue(toml.contains("config=\"demo.mixins.json\""))
        assertFalse(proj.resolve("src/main/resources/fabric.mod.json").exists())

        val buildGradle = proj.resolve("build.gradle").readText(UTF_8)
        assertTrue(buildGradle.contains("net.neoforged.moddev"))
        assertTrue(buildGradle.contains("2.0.140"))
        val props = proj.resolve("gradle.properties").readText(UTF_8)
        assertTrue(props.contains("neo_version=21.1.230"))
        val wrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText(UTF_8)
        assertTrue(wrapper.contains("gradle-8.14.4-bin.zip"))
    }

    @Test
    fun `refuses ambiguous mapping mode and official mode is noop`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        val ambig = tempDir.resolve("ambig")
        writeFabricProject(
            ambig,
            mappingsLine = "mappings \"net.fabricmc:yarn:1.21.1+build.3:v2\"\n    mappings loom.officialMojangMappings()",
            javaFiles = emptyMap()
        )
        val ambigRes = FabricToNeoForge1211MappingPass(sdk).apply(ambig)
        assertTrue(ambigRes.refusals.any { it.ruleId == "f2n.1211.mapping.refusal-ambiguous-mode" })

        val official = tempDir.resolve("official")
        writeFabricProject(
            official,
            mappingsLine = "mappings loom.officialMojangMappings()",
            javaFiles = mapOf(
                "com/example/demo/Official.java" to "package com.example.demo;\nimport net.minecraft.resources.ResourceLocation;\npublic class Official { ResourceLocation id; }\n"
            )
        )
        val offRes = FabricToNeoForge1211MappingPass(sdk).apply(official)
        assertTrue(offRes.refusals.isEmpty())
        assertTrue(offRes.changes.isEmpty())
    }

    @Test
    fun `explicitly refuses access widener and unsupported fabric apis`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("refuse-proj")
        writeFabricProject(
            proj,
            fabricModJson = """{"schemaVersion":1,"id":"demo","version":"1.0.0","accessWidener":"demo.accesswidener"}""",
            javaFiles = mapOf(
                "com/example/demo/Unsupported.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.renderer.v1.Renderer;
                    import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
                    public class Unsupported {}
                """.trimIndent()
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "f2n.1211.api.refusal-access-widener" })
        assertTrue(res.refusals.count { it.ruleId == "f2n.1211.api.refusal-unsupported-api" } >= 2)
    }

    @Test
    fun `explicitly refuses missing mapping tables for yarn project`() {
        val sdk = FabricToNeoForge1211SdkContext(null)
        val proj = tempDir.resolve("no-sdk")
        writeFabricProject(proj, javaFiles = emptyMap())
        val res = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "f2n.1211.mapping.refusal-missing-tables" })
    }

    @Test
    fun `explicitly refuses kotlin dsl build script`() {
        val sdk = FabricToNeoForge1211SdkContext(null)
        val proj = tempDir.resolve("kts")
        Files.createDirectories(proj.resolve("src/main/resources"))
        proj.resolve("build.gradle.kts").writeText("plugins { id(\"fabric-loom\") }\n", UTF_8)
        proj.resolve("src/main/resources/fabric.mod.json").writeText("""{"schemaVersion":1,"id":"demo","version":"1.0.0"}""", UTF_8)
        val res = FabricToNeoForge1211GradlePass(sdk).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-kotlin-dsl" })
    }
}

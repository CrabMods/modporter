package com.modporter.rules.fabric1171to1165

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric1171MigrationTest {
    @TempDir lateinit var tmp: Path
    private val route = requireNotNull(MigrationRoutes.get("fabric-1.17.1-to-fabric-1.16.5"))
    private val request = MigrationRoutes.planner.plan(route.source, route.target)
    private val context = MigrationEngine.context(request, allowExperimental = true)
    private val pair by lazy { sdk() }
    private val pass by lazy { provider(pair) }
    private val java = "src/main/java/example/Demo.java"
    private val metadata = "src/main/resources/fabric.mod.json"
    private val pack = "src/main/resources/pack.mcmeta"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"

    private fun provider(sdk: SdkPair?): Pass =
        RulePacks.create(route.rulePacks.single(), context, PipelineOptions(sdkPair = sdk)).single()

    private fun put(root: Path, file: String, text: String) {
        val path = root.resolve(file)
        Files.createDirectories(path.parent)
        path.writeText(text)
    }

    private fun project(name: String = "input"): Path {
        val root = tmp.resolve(name)
        put(root, "settings.gradle", """
            pluginManagement {
                repositories {
                    maven { url = 'https://maven.fabricmc.net/' }
                    gradlePluginPortal()
                }
            }
            rootProject.name = 'example'
        """.trimIndent())
        put(root, "gradle.properties", """
            minecraft_version=1.17.1
            yarn_mappings=1.17.1+build.65
            loader_version=0.14.21
            mod_version=1.17.1
        """.trimIndent())
        put(root, "build.gradle", """
            plugins { id 'fabric-loom' version '0.8-SNAPSHOT' }
            // sourceCompatibility = 16
            sourceCompatibility = JavaVersion.VERSION_16
            targetCompatibility = JavaVersion.VERSION_16
            version = project.mod_version
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
            }
            tasks.withType(JavaCompile).configureEach { options.release.set(16) }
        """.trimIndent())
        put(root, wrapper, "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.2-bin.zip\n")
        put(root, "gradle/wrapper/gradle-wrapper.jar", "unexecuted fixture")
        put(root, metadata, """{"schemaVersion":1,"id":"example","version":"1.17.1","depends":{"minecraft":"1.17.x","java":">=16","fabricloader":">=0.14.0"}}""")
        put(root, pack, """{"pack":{"pack_format":7,"description":"1.17.1"},"custom":{"pack_format":7}}""")
        put(root, java, """
            package example;
            import net.minecraft.nbt.NbtCompound;
            import net.minecraft.item.ItemStack;
            public class Demo {
                // getOrCreateSubNbt NbtCompound
                String message = "NbtCompound getOrCreateSubNbt";
                NbtCompound tag(ItemStack stack, String key) {
                    return stack.getOrCreateSubNbt(/*keep*/ key.trim());
                }
            }
        """.trimIndent())
        return root
    }

    private fun snapshot(root: Path) = Files.walk(root).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readAllBytes(it).toList() }
    }

    private fun refuses(root: Path, rule: String, worker: Pass = pass, reason: String? = null) {
        val before = snapshot(root)
        for (preview in listOf(true, false)) {
            val result = if (preview) worker.analyze(root) else worker.apply(root)
            assertEquals("fabric1171.$rule", result.refusals.single().ruleId, result.toString())
            if (reason != null) assertContains(result.refusals.single().reason, reason)
            assertTrue(result.changes.isEmpty() && result.fallbacks.isEmpty() && result.skipped.isEmpty())
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun renameThenThrowRestoresBothDestinations() {
        val root = project()
        val before = snapshot(root)
        val plan = DeferredPlan(root)
        for (file in listOf("gradle.properties", metadata)) {
            plan.at("properties", file)
            plan.stage("planned", "test")
        }
        var count = 0
        assertFailsWith<IOException> {
            plan.commit { from, to ->
                Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
                if (++count == 2) throw IOException("after rename")
            }
        }
        assertEquals(2, count)
        assertEquals(before, snapshot(root))
    }

    @Test fun recoveryPreservesAnotherWritersEditAndTheOriginal() {
        val root = project()
        val first = root.resolve("gradle.properties")
        val old = first.readText()
        val plan = DeferredPlan(root)
        for (file in listOf("gradle.properties", metadata)) {
            plan.at("properties", file)
            plan.stage("planned", "test")
        }
        val failure = assertFailsWith<IOException> {
            plan.commit { from, to ->
                if (to != first) {
                    first.writeText("other writer")
                    throw IOException("second move")
                }
                Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            }
        }
        assertEquals("other writer", first.readText())
        val saved = failure.suppressed.filterIsInstance<RecoveryFailure>().single()
        assertEquals(old, root.resolve(saved.backup).readText())
    }

    @Test fun traversalAndIndirectParentsAreRefusedWithoutWrites() {
        val root = project()
        val plan = DeferredPlan(root)
        val outside = tmp.resolve("outside")
        outside.writeText("sentinel")
        for (name in listOf("../outside", "src/../build.gradle", outside.toString())) {
            assertFailsWith<IllegalArgumentException> { plan.at("layout", name) }
        }
        val linkedRoot = project("linked-parent")
        val external = Files.createDirectories(tmp.resolve("external"))
        val regular = external.resolve("Regular.java")
        regular.writeText("class Regular {}")
        Files.createSymbolicLink(linkedRoot.resolve("src/main/java/alias"), external)
        val indirect = DeferredPlan(linkedRoot)
        indirect.at("layout", "src/main/java/alias/Regular.java")
        assertFailsWith<IllegalArgumentException> { indirect.exists() }
        refuses(linkedRoot, "layout")
        assertEquals("class Regular {}", regular.readText())

        Files.createSymbolicLink(root.resolve("src/main/java/Alias.java"), outside)
        refuses(root, "layout")
        assertEquals("sentinel", outside.readText())
    }

    @Test fun nestedDecoyWithArrowIsNeverATopLevelDependency() {
        val root = project()
        val build = root.resolve("build.gradle")
        build.writeText("// -> dependencies { }\n" + build.readText()
            .replace("dependencies {", "java { dependencies { } }\ndependencies {"))
        refuses(root, "gradle")
    }

    @Test fun escapedMixinKeyNeverReachesApiPublication() {
        val root = project()
        val file = root.resolve(metadata)
        file.writeText(file.readText().replaceFirst("{", """{"m\u0069xins":["custom.json"],"""))
        refuses(root, "metadata")
    }

    @Test fun rejectsCompilerAliasesInBothGamesMappingsAndLibraries() {
        val clean = pair
        YarnBindings.read(clean)
        val lock = clean.source.resolveSibling("sdk-lock.json")
        val original = lock.readText()
        val owner = "net/minecraft/item/Shadow.class"
        fun digest(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        for (path in listOf(clean.source, clean.target) + clean.sourceClasspath + clean.targetClasspath) {
            val bytes = Files.readAllBytes(path)
            val entries = JarFile(path.toFile()).use { jar ->
                jar.entries().asSequence().associate { it.name to jar.getInputStream(it).use { input -> input.readBytes() } }
            }
            fun inject(extra: String, duplicate: Boolean = false): SdkPair {
                val alias = "net/minecraft/item/Shadox.class"
                JarOutputStream(Files.newOutputStream(path)).use { out ->
                    for ((name, content) in entries + (extra to byteArrayOf(1))) {
                        out.putNextEntry(JarEntry(name))
                        out.write(content)
                        out.closeEntry()
                    }
                    if (duplicate) {
                        out.putNextEntry(JarEntry(alias))
                        out.write(2)
                        out.closeEntry()
                    }
                }
                if (duplicate) {
                    // Replace equal-length names in the local and central headers.
                    val raw = Files.readAllBytes(path).toString(Charsets.ISO_8859_1)
                    assertEquals(3, raw.split(alias).size)
                    Files.write(path, raw.replace(alias, owner).toByteArray(Charsets.ISO_8859_1))
                }
                lock.writeText(original.replace(digest(bytes), digest(Files.readAllBytes(path))))
                return requireNotNull(SdkPair.resolve(lock, context))
            }
            for (name in listOf("/$owner", "$owner/", "net//minecraft/item/Shadow.class", "net/./minecraft/item/Shadow.class",
                "net/../$owner", "net\\minecraft\\item\\Shadow.class", "META-INF/versions/16//$owner")) {
                val sdk = inject(name)
                val error = assertFailsWith<IllegalArgumentException>("$path: $name") { YarnBindings.read(sdk) }
                assertEquals("Noncanonical SDK class entry", error.message)
            }
            val versioned = inject("META-INF/versions/16/$owner")
            val versionError = assertFailsWith<IllegalArgumentException> { YarnBindings.read(versioned) }
            assertEquals("Conflicting SDK owner $owner", versionError.message)
            val conflict = inject(owner, duplicate = path == clean.source || path == clean.target)
            val error = assertFailsWith<IllegalArgumentException> { YarnBindings.read(conflict) }
            assertEquals("Conflicting SDK owner $owner", error.message)
            YarnBindings.read(inject("META-INF/versions/16/example/Shadow.class"))
            Files.write(path, bytes)
            lock.writeText(original)
        }
    }

    @Test fun rejectsLinkedArtifactsEvenWithTheCorrectDigestAndAnInTreeTarget() {
        val clean = pair
        val lock = clean.source.resolveSibling("sdk-lock.json")
        val original = lock.readText()
        for (artifact in listOf(clean.source, clean.targetClasspath.first())) {
            val name = artifact.fileName.toString()
            val directory = Files.createDirectory(lock.resolveSibling("real-$name"))
            val copy = Files.copy(artifact, directory.resolve(name))
            Files.createSymbolicLink(lock.resolveSibling("link-$name"), copy)
            Files.createSymbolicLink(lock.resolveSibling("parent-$name"), directory)
            for (alias in listOf("link-$name", "parent-$name/$name")) {
                lock.writeText(original.replace("\"$name\"", "\"$alias\""))
                val error = assertFailsWith<IllegalArgumentException> { SdkPair.resolve(lock, context) }
                assertEquals("SDK artifact outside the lock directory", error.message)
            }
            lock.writeText(original.replace("\"$name\"", "\"real-$name/$name\""))
            YarnBindings.read(requireNotNull(SdkPair.resolve(lock, context)))
            lock.writeText(original)
        }
    }

    @Test fun rejectIndirectSdkLockBeforeReadingItsPayload() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.17.1-to-fabric-1.16.5"))
        val context = com.modporter.routes.MigrationContext(route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), allowExperimental = true)
        val outside = tmp.resolve("outside-lock.json")
        outside.writeText("not a lock")
        val dir = Files.createDirectory(tmp.resolve("locks"))
        val link = Files.createSymbolicLink(dir.resolve("sdk.json"), outside)
        for (input in listOf(link, dir.resolve("../outside-lock.json"))) {
            val refusal = assertFailsWith<IllegalArgumentException> {
                com.modporter.registry.SdkPair.resolve(input, context)
            }
            assertEquals("Unsafe SDK lock path", refusal.message)
        }
        assertEquals("not a lock", outside.readText())
    }

    @Test fun reportsRedactCredentialSegmentsAndUntrustedContextEvidence() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.17.1-to-fabric-1.16.5"))
        val facts = listOf("/private/sdk-canary: loader=fabric", "src/../sdk-canary: minecraft=1.17.1",
            "src/main/resources/fabric.mod.json: loader=fabric")
        val context = com.modporter.routes.MigrationContext(route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), sourceEvidence = facts, allowExperimental = true)
        val result = com.modporter.core.pipeline.PipelineResult(emptyList(), false, migrationContext = context)
        val markdown = tmp.resolve("evidence.md")
        ReportGenerator().generate(result, markdown)
        assertTrue("sdk-canary" !in markdown.readText())
        assertEquals(2, markdown.readText().lines().count { it == "- Source evidence: [redacted]" })
        assertTrue(facts.last() in markdown.readText())
        for (segment in listOf("\$HOMEPATH", "\$HOME", "token=CANARY")) {
            val safe = com.modporter.report.publicPath(Path.of("src", segment, "Bad.java"))
            assertTrue(segment !in safe.toString() && safe.fileName.toString() == "Bad.java")
        }
    }

    @Test fun `ServiceLoader requires opt in and a paired SDK`() {
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(request) }
        assertEquals(16, context.source.javaRelease)
        assertEquals(8, context.target.javaRelease)
        assertFailsWith<IllegalArgumentException> { SdkPair.resolve(null, context) }
        refuses(project(), "sdk", provider(null))
    }

    @Test fun `one preview one commit and only bound versions and tokens change`() {
        val root = project()
        val before = snapshot(root)
        val preview = pass.analyze(root)
        assertEquals(0, preview.errorCount, preview.toString())
        assertEquals(before, snapshot(root))
        val result = pass.apply(root)
        assertEquals(preview, result)
        assertEquals(setOf("gradle", "properties", "wrapper", "metadata", "pack", "java"),
            result.changes.map { it.ruleId.substringAfter('.') }.toSet())
        val build = root.resolve("build.gradle").readText()
        assertContains(build, "version '1.8.13'")
        assertContains(build, "// sourceCompatibility = 16")
        assertEquals(2, Regex("VERSION_1_8").findAll(build).count())
        assertContains(build, "options.release.set(8)")
        val properties = root.resolve("gradle.properties").readText()
        assertContains(properties, "minecraft_version=1.16.5")
        assertContains(properties, "yarn_mappings=1.16.5+build.1")
        assertContains(properties, "loader_version=0.16.14")
        assertContains(properties, "mod_version=1.17.1")
        assertContains(root.resolve(wrapper).readText(), "gradle-8.10.2-bin.zip")
        assertContains(root.resolve(wrapper).readText(), "distributionSha256Sum=31c55713")
        val mod = JsonParser.parseString(root.resolve(metadata).readText()).asJsonObject
        assertEquals("1.17.1", mod["version"].asString)
        assertEquals(">=1.16.5 <1.17", mod["depends"].asJsonObject["minecraft"].asString)
        assertEquals(">=8", mod["depends"].asJsonObject["java"].asString)
        val resource = JsonParser.parseString(root.resolve(pack).readText()).asJsonObject
        assertEquals(6, resource["pack"].asJsonObject["pack_format"].asInt)
        assertEquals(7, resource["custom"].asJsonObject["pack_format"].asInt)
        val migrated = root.resolve(java).readText()
        assertContains(migrated, "import net.minecraft.nbt.CompoundTag;")
        assertContains(migrated, "CompoundTag tag(")
        assertContains(migrated, "stack.getOrCreateSubTag(/*keep*/ key.trim())")
        assertContains(migrated, "// getOrCreateSubNbt NbtCompound")
        assertContains(migrated, "\"NbtCompound getOrCreateSubNbt\"")
    }

    @Test fun `literal coordinates and exact range with no pack are valid`() {
        val root = project()
        Files.delete(root.resolve(pack))
        put(root, metadata, root.resolve(metadata).readText().replace("1.17.x", "1.17.1"))
        put(root, "gradle.properties", "mod_version=1.17.1\n")
        val gradle = root.resolve("build.gradle")
        gradle.writeText(gradle.readText().replace("${'$'}{project.minecraft_version}", "1.17.1")
            .replace("${'$'}{project.loader_version}", "0.14.21")
            .replace("${'$'}{project.yarn_mappings}", "1.17.1+build.65"))
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertContains(gradle.readText(), "minecraft:1.16.5")
        assertContains(gradle.readText(), "yarn:1.16.5+build.1:v2")
        assertContains(root.resolve(metadata).readText(), "\"minecraft\": \"1.16.5\"")
        assertFalse(Files.exists(root.resolve(pack)))
    }

    @Test fun `Groovy scopes preserve comments and bound interpolation while editing token spans`() {
        val root = project()
        val file = root.resolve("build.gradle")
        val comment = "// } plugins { id 'fabric-loom' version '99.0' }"
        val version = "\"\${project.loom_version}\""
        file.writeText(comment + "\n" + file.readText().replace("'0.8-SNAPSHOT'", version)
            .replace("options.release.set(16)", "it.options.release = 16; it.options.encoding = 'UTF-8'"))
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText() + "\nloom_version=0.8-SNAPSHOT\n")
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertContains(file.readText(), comment)
        assertContains(file.readText(), version)
        assertContains(file.readText(), "it.options.release = 8; it.options.encoding = 'UTF-8'")
        assertContains(props.readText(), "loom_version=1.8.13")
    }

    @Test fun `reject build indirection plugins duplicate versions and alternate layouts`() {
        val cases = listOf(
            "build.gradle" to "\napply from: 'other.gradle'",
            "build.gradle" to "\nsourceCompatibility = 16",
            "build.gradle" to "\nif (false) { targetCompatibility = 16 }",
            "build.gradle" to "\nplugins { id 'unknown' }",
            "build.gradle" to "\njava { delegate -> }",
            "build.gradle" to "\nrepositories { -> mavenCentral() }",
            "build.gradle" to "\nrepositories { mavenCentral() }.configure { }",
            "build.gradle" to "\njava {",
            "build.gradle" to "\ndef fake = \"minecraft_version=1.17.1\"",
            "settings.gradle" to "\ninclude ':other'",
            "gradle.properties" to "\nminecraft_version=1.17.1",
            wrapper to "distributionUrl=https://example.org/gradle-7.2-bin.zip"
        )
        for ((i, pair) in cases.withIndex()) {
            val root = project("bad$i")
            val file = root.resolve(pair.first)
            file.writeText(file.readText() + pair.second)
            refuses(root, when (pair.first) {
                wrapper -> "wrapper"
                "gradle.properties" -> "properties"
                else -> "gradle"
            })
        }
        for ((i, path) in listOf("gradle/libs.versions.toml", "build.gradle.kts", "src/client/java/Client.java",
            "src/main/resources/data/example/recipes/copper.json", "src/main/resources/example.mixins.json").withIndex()) {
            val root = project("layout$i")
            put(root, path, "")
            refuses(root, "layout")
        }
        val root = project("plugin")
        val build = root.resolve("build.gradle")
        build.writeText(build.readText().replace("fabric-loom", "org.example.other"))
        refuses(root, "gradle")
    }

    @Test fun `reject conflicting metadata and unmapped integrations after build planning`() {
        for ((i, patch) in listOf(
            """"minecraft":"*" """, """"minecraft":["1.17.1"]""",
            """"minecraft":"1.17.1","minecraft":"1.17.x"""",
            """"minecraft":"1.17.1","java":">=17"""", """"minecraft":"1.17.1","external":"*""""
        ).withIndex()) {
            val root = project("badmeta$i")
            put(root, metadata, """{"schemaVersion":1,"depends":{$patch}}""")
            refuses(root, "metadata")
        }
        val mixin = project("mixin")
        put(mixin, metadata, """{"schemaVersion":1,"mixins":["example.json"],"depends":{"minecraft":"1.17.1"}}""")
        refuses(mixin, "metadata")
        for ((i, format) in listOf("6", "7.0", "\"7\"", "7,\"pack_format\":7", "null").withIndex()) {
            val root = project("badpack$i")
            put(root, pack, """{"pack":{"pack_format":$format}}""")
            refuses(root, "pack")
        }
    }

    @Test fun `unrelated local types parameters and overloads retain their bindings`() {
        val root = project()
        val unrelated = """
            package example;
            class Other {
                static class NbtCompound { int getNbt() { return 42; } }
                int a(NbtCompound stack) { return stack.getNbt(); }
                int b() { class ItemStack { int getNbt() { return 3; } }
                    ItemStack stack = new ItemStack(); return stack.getNbt(); }
                static class Objects { static int requireNonNullElse(int a, int b) { return b; } }
                int c() { return Objects.requireNonNullElse(1, 2); }
            }
        """.trimIndent()
        put(root, "src/main/java/example/Other.java", unrelated)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(unrelated, root.resolve("src/main/java/example/Other.java").readText())
    }

    @Test fun `target shadowing is refused even when the translated expression compiles`() {
        val root = project()
        put(root, java, """
            package example;
            import net.minecraft.nbt.NbtCompound;
            class Demo { static class CompoundTag {} NbtCompound value; }
        """.trimIndent())
        refuses(root, "java")
    }

    @Test fun `a compatible field chain cannot replace the generated JDK null check`() {
        val root = project()
        put(root, java, """
            package example;
            import java.util.Objects;
            class Demo {
                static final Root java = new Root();
                static class Root { final Util util = new Util(); }
                static class Util { final Fake Objects = new Fake(); }
                static class Fake {
                    <T> T requireNonNull(T value, String message) { return null; }
                }
                String read(String value, String fallback) {
                    return Objects.requireNonNullElse(value, fallback);
                }
            }
        """.trimIndent())
        refuses(root, "java", reason = "java.util.Objects.requireNonNull(Object, String)")
    }

    @Test fun `fully qualified NBT types require exact mapping evidence on both sides`() {
        val root = project()
        put(root, java, """
            package example;
            class Demo {
                net.minecraft.nbt.NbtList list = new net.minecraft.nbt.NbtList();
                net.minecraft.nbt.NbtElement element;
                net.minecraft.nbt.NbtCompound tag(net.minecraft.item.ItemStack stack) {
                    stack.setNbt(new net.minecraft.nbt.NbtCompound());
                    return stack.getNbt();
                }
            }
        """.trimIndent())
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        val text = root.resolve(java).readText()
        assertContains(text, "net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag()")
        assertContains(text, "net.minecraft.nbt.Tag element")
        assertContains(text, "stack.setTag(new net.minecraft.nbt.CompoundTag())")
        assertContains(text, "return stack.getTag()")
    }

    @Test fun `Fabric API constraints require paired artifacts and matching property ownership`() {
        val root = project()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText().replace("dependencies {", """
            dependencies {
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
        """.trimIndent()))
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText() + "\nfabric_version=0.46.1+1.17\n")
        put(root, metadata, """{"schemaVersion":1,"id":"sample","version":"1","depends":{"minecraft":"~1.17.1","fabric":">=0.46.1+1.17"}}""")
        refuses(root, "gradle")
        val result = provider(sdk(withApi = true)).apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertContains(props.readText(), "fabric_version=0.42.0+1.16")
        assertContains(root.resolve(metadata).readText(), "\"fabric\": \">=0.42.0+1.16\"")
    }

    @Test fun `one late unsupported file cancels every planned change and no transaction leaks`() {
        val cases = listOf(
            "record Extra(String name) {}",
            "class Extra { boolean test(Object v) { return v instanceof String s && !s.isEmpty(); } }",
            "class Extra { net.minecraft.entity.passive.AxolotlEntity animal; }",
            "class Extra { String s = \"a\".repeat(2); }",
            "class Extra { Unknown x; }",
            "class Extra { Object bad() { return java.util.Objects /*keep*/ .requireNonNullElse(null, this); } }",
            "class Extra { Object bad() { return ((java.util.Objects)null).requireNonNullElse(null, this); } }",
            "@org.spongepowered.asm.mixin.Mixin(String.class) class Extra {}"
        )
        for ((i, body) in cases.withIndex()) {
            val root = project("late$i")
            put(root, "src/main/java/example/Extra.java", "package example;\n$body")
            refuses(root, "java")
        }
        assertEquals(0, pass.apply(project("fresh")).errorCount)
    }

    @Test fun `capture evaluates both arguments once in order even on nonnull first`() {
        val root = project()
        put(root, java, """
            package example;
            import java.util.Objects;
            public class Demo {
                static String log = "";
                static String take(String label, String value) { log += label; return value; }
                public static String run(String a, String b) {
                    log = "";
                    String out = Objects.requireNonNullElse(take("a", a), /*keep*/ take("b", b));
                    return log + out;
                }
            }
        """.trimIndent())
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertContains(root.resolve(java).readText(), "/*keep*/")
        val out = Files.createDirectories(tmp.resolve("capture"))
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "--release", "8",
            "-d", out.toString(), root.resolve(java).toString()))
        URLClassLoader(arrayOf(out.toUri().toURL()), null).use { loader ->
            val run = loader.loadClass("example.Demo").getMethod("run", String::class.java, String::class.java)
            assertEquals("abfirst", run.invoke(null, "first", "second"))
            assertEquals("absecond", run.invoke(null, null, "second"))
            val error = assertFailsWith<InvocationTargetException> { run.invoke(null, null, null) }
            assertIs<NullPointerException>(error.cause)
        }
    }

    @Test fun `matching spellings without shared intermediary identity do not authorize a rewrite`() {
        refuses(project(), "java", provider(sdk(mismatched = true)))
    }

    @Test fun `changed preimage aborts commit before touching other files`() {
        val root = project()
        val plan = DeferredPlan(root)
        for (file in listOf("build.gradle", metadata)) {
            plan.at("gradle", file)
            plan.stage("not installed", "test")
        }
        put(root, metadata, "concurrent edit")
        val before = snapshot(root)
        assertFailsWith<IllegalArgumentException> { plan.commit() }
        assertEquals(before, snapshot(root))
    }

    @Test fun `second installation failure restores the first file and removes staging files`() {
        val root = project()
        val before = snapshot(root)
        val plan = DeferredPlan(root)
        for (file in listOf("gradle.properties", metadata)) {
            plan.at("properties", file)
            plan.stage("changed", "test")
        }
        var n = 0
        assertFailsWith<IOException> {
            plan.commit { staged, destination ->
                if (++n == 2) throw IOException("second installation failed")
                Files.move(staged, destination, ATOMIC_MOVE, REPLACE_EXISTING)
            }
        }
        assertEquals(2, n)
        assertEquals(before, snapshot(root))
    }

    @Test fun `backup deletion after the last move leaves a committed result and attempts all cleanup`() {
        val root = project()
        val preview = pass.analyze(root)
        val attempted = mutableListOf<Path>()
        val worker = Fabric1171Backport(pair) { plan ->
            plan.commit(cleanup = { temp ->
                assertContains(root.resolve(java).readText(), "CompoundTag tag(")
                attempted.add(temp)
                if (attempted.size == 1) throw IOException("private-cleanup $temp")
                Files.delete(temp)
            })
        }
        val result = worker.apply(root)
        assertEquals(0, result.errorCount)
        assertEquals(preview.changes, result.changes)
        assertEquals(6, attempted.size)
        assertTrue(attempted.all { it.fileName.toString().endsWith(".old") })
        assertEquals(listOf(attempted.first()), attempted.filter { Files.exists(it) })
        assertContains(result.notes.single().text, root.relativize(attempted.first()).invariantSeparatorsPathString)
        assertContains(root.resolve("gradle.properties").readText(), "minecraft_version=1.16.5")
        assertFalse("private-cleanup" in result.toString() || root.toString() in result.toString())
    }

    @Test fun `failed restore and cleanup retain recovery paths without replacing the install failure`() {
        val root = project()
        val original = root.resolve("build.gradle").readText()
        val primary = IOException("private-install $root")
        val worker = Fabric1171Backport(pair) { plan ->
            var count = 0
            plan.commit(
                cleanup = { throw IOException("private-cleanup $it") },
                restore = { _, _ -> throw IOException("private-restore $root") },
                install = { staged, destination ->
                    if (++count == 2) throw primary
                    Files.move(staged, destination, ATOMIC_MOVE, REPLACE_EXISTING)
                }
            )
        }
        val result = worker.apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isEmpty())
        val recovery = primary.suppressed.filterIsInstance<RecoveryFailure>().single()
        assertEquals(Path.of("build.gradle"), recovery.destination)
        assertEquals(original, root.resolve(recovery.backup).readText())
        val cleanup = primary.suppressed.filterIsInstance<CleanupFailure>()
        assertTrue(cleanup.isNotEmpty() && cleanup.none { it.temp == recovery.backup })
        val error = result.errors.single()
        assertContains(error, "Rollback failed")
        assertContains(error, recovery.backup.invariantSeparatorsPathString)
        for (warning in cleanup) assertContains(error, warning.temp.invariantSeparatorsPathString)
        assertFalse("private-" in error || root.toString() in error)
    }

    @Test fun `JSON and Markdown are portable across unrelated project and report roots`() {
        val reports = Files.createDirectories(tmp.resolve("reports"))
        fun render(label: String, result: PassResult): Pair<String, String> {
            val pipeline = PipelineResult(listOf(result), dryRun = false, migrationContext = context)
            val ledger = reports.resolve("$label.json")
            val markdown = reports.resolve("$label.md")
            val generator = ReportGenerator()
            generator.generateRuleReport(pipeline, ledger)
            generator.generate(pipeline, markdown)
            for (text in listOf(ledger.readText(), markdown.readText(), result.toString())) {
                assertFalse("host-canary" in text || "secret-canary" in text || tmp.toString() in text)
            }
            return ledger.readText() to markdown.readText()
        }
        fun exercise(label: String): List<Pair<String, String>> {
            val root = project("host-canary-$label")
            val original = root.resolve(metadata).readText()
            put(root, metadata, original.dropLast(1) + ""","token":"secret-canary"}""")
            val applied = pass.apply(root)
            assertEquals(0, applied.errorCount)
            assertTrue(applied.changes.all { !it.file.isAbsolute && '\\' !in it.file.toString() })
            val success = render("$label-applied", applied)
            val invalid = project("host-canary-bad-$label")
            put(invalid, metadata, """{"secret-canary":1,"secret-canary":2}""")
            val rejected = render("$label-refused", pass.apply(invalid))
            assertContains(rejected.first, metadata)
            assertContains(rejected.second, metadata)
            val broken = Fabric1171Backport(pair) { plan ->
                plan.commit { _, dest -> throw IOException("secret-canary $dest") }
            }
            put(invalid, metadata, original)
            val failed = render("$label-failed", broken.apply(invalid))
            assertContains(failed.first, "Project installation failed")
            assertContains(failed.second, "Project installation failed")
            return listOf(success, rejected, failed)
        }
        assertEquals(exercise("one"), exercise("two"))
    }

    @Test fun lockedGameMappingsAndLibrariesCannotExtendTheCompilerClasspath() {
        val root = project()
        assertEquals("0.16.14", YarnBindings.read(pair).target.loader)
        for (name in listOf("source.jar", "target.jar", "loader-source.jar", "loader-target.jar",
            "yarn-1.17.1+build.65-v2.jar", "yarn-1.16.5+build.1-v2.jar")) {
            val locked = sdk(manifestIn = name)
            val error = assertFailsWith<IllegalArgumentException>(name) { YarnBindings.read(locked) }
            assertEquals("Unlocked SDK manifest class path", error.message, name)
            refuses(root, "sdk", provider(locked))
        }
    }

    private fun sdk(mismatched: Boolean = false, withApi: Boolean = false, manifestIn: String? = null): SdkPair {
        val dir = Files.createDirectories(tmp.resolve("sdk-$mismatched-$withApi"))
        fun archive(name: String, entries: Map<String, ByteArray>): Map<String, String> {
            val jar = dir.resolve(name)
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                if (name == manifestIn) {
                    out.putNextEntry(JarEntry("META-INF/MANIFEST.MF"))
                    out.write("Manifest-Version: 1.0\r\nClass-Path: unlisted.jar\r\n\r\n".toByteArray())
                    out.closeEntry()
                }
                for ((path, bytes) in entries) {
                    out.putNextEntry(JarEntry(path))
                    out.write(bytes)
                    out.closeEntry()
                }
            }
            val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)))
            return mapOf("path" to name, "sha256" to sha)
        }
        if (manifestIn != null) archive("unlisted.jar", mapOf("external/Extra.class" to byteArrayOf(1)))
        val lock = mutableMapOf<String, Any>("schema" to "modporter.sdk-pair.v1", "route" to route.id)
        for (src in listOf(true, false)) {
            val side = if (src) "source" else "target"
            val loaderVersion = if (src) "0.14.21" else "0.16.14"
            val loader = archive("loader-$side.jar", mapOf("fabric.mod.json" to
                """{"id":"fabricloader","version":"$loaderVersion"}""".toByteArray()))
            val version = if (src) "1.17.1" else "1.16.5"
            val tag = if (src) "NbtCompound" else "CompoundTag"
            val list = if (src) "NbtList" else "ListTag"
            val element = if (src) "NbtElement" else "Tag"
            val suffix = if (src) "Nbt" else "Tag"
            val method = if (src) "getOrCreateSubNbt" else "getOrCreateSubTag"
            val code = dir.resolve(side)
            for (name in listOf(tag, list, element)) {
                put(code, "net/minecraft/nbt/$name.java", "package net.minecraft.nbt; public class $name {}")
            }
            put(code, "net/minecraft/item/ItemStack.java", """
                package net.minecraft.item;
                import net.minecraft.nbt.$tag;
                public class ItemStack {
                    public $tag $method(String key) { return new $tag(); }
                    public $tag get$suffix() { return new $tag(); }
                    public void set$suffix($tag value) {}
                }
            """.trimIndent())
            put(code, "org/spongepowered/asm/mixin/Mixin.java",
                "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?> value(); }")
            if (src) put(code, "net/minecraft/entity/passive/AxolotlEntity.java",
                "package net.minecraft.entity.passive; public class AxolotlEntity {}")
            val classes = Files.createDirectories(dir.resolve("classes-$side"))
            val files = Files.walk(code).use { paths -> paths.filter { Files.isRegularFile(it) }.map { it.toString() }.toList() }
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none",
                "--release", if (src) "16" else "8", "-d", classes.toString(), *files.toTypedArray()))
            val entries = Files.walk(classes).use { paths ->
                paths.filter { Files.isRegularFile(it) }.toList().associate {
                    classes.relativize(it).invariantSeparatorsPathString to Files.readAllBytes(it)
                }
            }
            lock[side] = archive("$side.jar", entries + ("version.json" to """{"id":"$version"}""".toByteArray()))
            val intermediary = if (mismatched && !src) "method_2" else "method_1"
            val tiny = "tiny\t2\t0\tintermediary\tnamed\n" +
                "c\tnet/minecraft/class_2487\tnet/minecraft/nbt/$tag\n" +
                "c\tnet/minecraft/class_2499\tnet/minecraft/nbt/$list\n" +
                "c\tnet/minecraft/class_2520\tnet/minecraft/nbt/$element\n" +
                "c\tnet/minecraft/class_1799\tnet/minecraft/item/ItemStack\n" +
                "\tm\t()Lnet/minecraft/class_2487;\tmethod_3\tget$suffix\n" +
                "\tm\t(Lnet/minecraft/class_2487;)V\tmethod_4\tset$suffix\n" +
                "\tm\t(Ljava/lang/String;)Lnet/minecraft/class_2487;\t$intermediary\t$method\n"
            val yarn = if (src) "1.17.1+build.65" else "1.16.5+build.1"
            val cp = mutableListOf(loader, archive("yarn-$yarn-v2.jar",
                mapOf("mappings/mappings.tiny" to tiny.toByteArray())))
            if (withApi) {
                val api = if (src) "0.46.1+1.17" else "0.42.0+1.16"
                cp += archive("api-$side.jar", mapOf("fabric.mod.json" to
                    """{"id":"fabric","version":"$api"}""".toByteArray()))
            }
            lock[side + "Classpath"] = cp
        }
        val file = dir.resolve("sdk-lock.json")
        file.writeText(Gson().toJson(lock))
        return requireNotNull(SdkPair.resolve(file, context))
    }
}

package com.modporter.rules

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612LibraryMixinGuards
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

/**
 * Library mixin version guard (modporter.library-mixin-guard.v1): a library port without a mod ships its generated mixin
 * configuration with a manifest; a consuming mod's port declares it under its own name with a generated guard.
 */
class Neo2612LibraryMixinGuardsTest {
    @TempDir lateinit var temp: Path

    private val target = PlatformCoordinate("neoforge", "26.1.2")
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), target), allowExperimental = true)
    private val sha = "045d64d5626213716ae83f0e8c2ef11f3832e9b4a9388b91025151540c8b8127"
    private fun mixin(name: String) = Neo2612GeneratedMixins.Mixin(name, "package @PACKAGE@;\npublic abstract class $name {}\n",
        "net.minecraft.world.level.chunk.LevelChunk", "net/minecraft/world/level/chunk/LevelChunk.java", sha, family = "block removal")
    private fun put(root: Path, relative: String, text: String) = root.resolve(relative).also { it.parent.createDirectories(); it.writeText(text) }

    /** A library like Registrate: no mods.toml in its main source set, rootProject.name and a literal version. */
    private fun library(version: String = "MC1.21-1.3.0+67"): Path = temp.resolve("prooflib").createDirectories().also { root ->
        put(root, "settings.gradle", "rootProject.name = 'ProofLib'\n")
        put(root, "build.gradle", "plugins {\n    id 'java'\n}\n\nversion = \"$version\"\n")
        put(root, "src/main/java/example/lib/Lib.java", "package example.lib;\npublic class Lib {}\n")
    }

    private fun libraryPort(names: List<String>): Pair<Path, Neo2612GeneratedMixins> {
        val root = library()
        val mixins = Neo2612GeneratedMixins()
        names.forEach { mixins.register(root, mixin(it)) }
        val result = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        return root to mixins
    }

    @Test fun `a library port ships its generated configuration with a manifest and declares no mod`() {
        val (root, mixins) = libraryPort(listOf("LegacyBlockRemovalMixin"))
        assertTrue(mixins.isLibrary(root))
        val config = root.resolve("src/main/resources/META-INF/modporter/prooflib.mixins.json")
        assertTrue(config.readText().contains("  \"package\": \"com.modporter.generated.prooflib.v2612.mixin\",\n"), config.readText())
        assertEquals("library=prooflib\nversion=MC1.21-1.3.0+67\nmixinConfiguration=META-INF/modporter/prooflib.mixins.json\n",
            root.resolve("src/main/resources/META-INF/modporter/prooflib.properties").readText())
        assertFalse(root.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
        assertFalse(root.resolve("src/main/templates").exists())
        assertEquals(root.resolve("src/main/java/com/modporter/generated/prooflib/v2612/mixin/LegacyBlockRemovalMixin.java"),
            mixins.javaSources(root).keys.single())
    }

    @Test fun `a library port without a literal version fails closed`() {
        val root = library()
        put(root, "build.gradle", "plugins {\n    id 'java'\n}\n\nversion = project.mod_version\n")
        val mixins = Neo2612GeneratedMixins()
        mixins.register(root, mixin("LegacyBlockRemovalMixin"))
        val result = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(result.errors.any { "literal project version" in it }, result.errors.joinToString())
        assertFalse(root.resolve("src/main/resources/META-INF/modporter/prooflib.properties").exists())
    }

    /** The library port's jar (its generated configuration and manifest) pinned in a catalog. */
    private fun catalog(libraryRoot: Path, extra: Map<String, String> = emptyMap()): Pair<PortCandidateCatalog, Path> {
        val base = temp.resolve("catalog").createDirectories()
        val jar = base.resolve("maven/org/example/prooflib-port/1.0/prooflib-port-1.0.jar").also { it.parent.createDirectories() }
        ZipOutputStream(jar.outputStream()).use { zip ->
            for (name in listOf("prooflib.properties", "prooflib.mixins.json")) {
                zip.putNextEntry(ZipEntry("META-INF/modporter/$name"))
                zip.write(libraryRoot.resolve("src/main/resources/META-INF/modporter/$name").readBytes())
                zip.closeEntry()
            }
            for ((name, text) in extra) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
        }
        val receipt = put(base, "receipt.json", "{}")
        fun sha(file: Path) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val file = put(base, "ports.json", """
            {"schemaVersion":1,"candidates":[{"sourceModule":"example:prooflib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example:prooflib-port:1.0",
             "repository":"maven","sha256":"${sha(jar)}","upstreamUrl":"https://example.invalid/prooflib","sourceRevision":"${"a".repeat(40)}",
             "license":"MIT","packagePrefixes":["example.lib."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
        """.trimIndent())
        return PortCandidateCatalog.load(file) to jar
    }

    private fun consumer(): Path = temp.resolve("consumer").createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=proofconsumera\n")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", "license=\"MIT\"\n\n[[mods]]\nmodId=\"proofconsumera\"\n")
    }

    private fun guards(catalog: PortCandidateCatalog, jar: Path) =
        Neo2612LibraryMixinGuards(catalog, target) { listOf(ResolvedSourceModule("example", "prooflib", "1.0", jar, "compileClasspath")) }

    @Test fun `a consuming mod declares the library configuration under its own name with the generated guard`() {
        val (library, _) = libraryPort(listOf("LegacyBlockRemovalMixin"))
        val (catalog, jar) = catalog(library)
        val root = consumer()
        val result = guards(catalog, jar).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val shipped = library.resolve("src/main/resources/META-INF/modporter/prooflib.mixins.json").readText()
        val declared = root.resolve("src/main/resources/proofconsumera.prooflib.modporter.mixins.json").readText()
        val plugin = "  \"plugin\": \"com.modporter.generated.proofconsumera.v2612.librarymixins.prooflib.ModporterLibraryMixinGuard\",\n"
        // The declared configuration without the plugin line is byte-identical to the shipped one; the line follows "package".
        assertEquals(shipped, declared.replace(plugin, ""))
        assertTrue(declared.contains("  \"package\": \"com.modporter.generated.prooflib.v2612.mixin\",\n$plugin"), declared)
        val guard = root.resolve("src/main/java/com/modporter/generated/proofconsumera/v2612/librarymixins/prooflib/ModporterLibraryMixinGuard.java").readText()
        assertTrue(guard.startsWith("// SPDX-License-Identifier: Apache-2.0\npackage com.modporter.generated.proofconsumera.v2612.librarymixins.prooflib;\n"), guard)
        for (literal in listOf("CONSUMER = \"proofconsumera\"", "LIBRARY = \"prooflib\"", "GENERATED_VERSION = \"MC1.21-1.3.0+67\"",
                "CONFIGURATION = \"proofconsumera.prooflib.modporter.mixins.json\"", "LIBRARY_MANIFEST = \"META-INF/modporter/prooflib.properties\"",
                "\"  \\\"plugin\\\": \\\"com.modporter.generated.proofconsumera.v2612.librarymixins.prooflib.ModporterLibraryMixinGuard\\\",\\n\"",
                "return new Error(message);")) {
            assertTrue(guard.contains(literal), literal)
        }
        for (placeholder in listOf("@PACKAGE@", "@CONSUMER@", "@LIBRARY@", "@VERSION@", "@CONFIGURATION@", "@MANIFEST@")) {
            assertFalse(guard.contains(placeholder), "unsubstituted placeholder $placeholder")
        }
        val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(toml.endsWith("\n[[mixins]]\n    config = \"proofconsumera.prooflib.modporter.mixins.json\"\n"), toml)
        assertTrue(result.notes.single().text.contains("MC1.21-1.3.0+67"), result.notes.single().text)
        // A second run changes nothing.
        val again = guards(catalog, jar).apply(root)
        assertTrue(again.errors.isEmpty() && again.changes.isEmpty(), again.errors.joinToString())
    }

    @Test fun `a consumer without linked library mixins is unchanged`() {
        val (library, _) = libraryPort(listOf("LegacyBlockRemovalMixin"))
        val (catalog, jar) = catalog(library)
        val root = consumer()
        val result = Neo2612LibraryMixinGuards(catalog, target) { emptyList() }.apply(root)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty())
        assertFalse(root.resolve("src/main/resources/proofconsumera.prooflib.modporter.mixins.json").exists())
        assertEquals(listOf("prooflib"), guards(catalog, jar).linked().map { it.library })
    }

    @Test fun `library manifests that are not the generated layout fail closed`() {
        val (library, _) = libraryPort(listOf("LegacyBlockRemovalMixin"))
        val manifest = library.resolve("src/main/resources/META-INF/modporter/prooflib.properties")
        // A mod declares its own mixins; a manifest beside a mods.toml [[mods]] is refused.
        val (modCatalog, modJar) = catalog(library, mapOf("META-INF/neoforge.mods.toml" to "[[mods]]\nmodId=\"prooflib\"\n"))
        assertTrue(guards(modCatalog, modJar).apply(consumer()).errors.any { "declares a mod" in it })
        manifest.writeText(manifest.readText() + "extra=1\n")
        val (catalog, jar) = catalog(library)
        val root = consumer()
        assertTrue(guards(catalog, jar).apply(root).errors.any { "not a generated" in it })
        assertFalse(root.resolve("src/main/resources/proofconsumera.prooflib.modporter.mixins.json").exists())
    }

    /** A proof mixin of the hidden-server guard proof: it counts its own invocation in the library's ProofCounter. */
    private fun proofMixin(name: String, method: String, side: Neo2612GeneratedMixins.Side) = Neo2612GeneratedMixins.Mixin(name, """
        package @PACKAGE@;

        import com.modporter.proof.prooflib.ProofCounter;
        import net.minecraft.server.dedicated.DedicatedServer;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

        /** A library-owned generated mixin of the library mixin guard proof. */
        @Mixin(DedicatedServer.class)
        public abstract class $name {
            @Inject(method = "initServer", at = @At("HEAD"))
            private void modporter${'$'}$method(CallbackInfoReturnable<Boolean> callback) {
                ProofCounter.increment("$name");
            }
        }
    """.trimIndent() + "\n", "net.minecraft.server.dedicated.DedicatedServer", "net/minecraft/server/dedicated/DedicatedServer.java", sha, side, family = "guard proof")

    /**
     * The generated half of the hidden-server guard proof (S:/modporter-2612/evidence/library-mixin-version-guard): prooflib
     * 1.0.0 (ProofLibMixinOne common) and 2.0.0 (One client, Two server) as library ports, then consumers a (1.0.0), b and c
     * (2.0.0) as consuming mods of the pinned library jars. With MODPORTER_LIBRARY_MIXIN_GUARD_FIXTURE=<dir> the generated
     * files are also written there, laid out as the proof project's source sets.
     */
    @Test fun `the guard proof fixture is generated by the library and consumer passes`() {
        val out = System.getenv("MODPORTER_LIBRARY_MIXIN_GUARD_FIXTURE")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
        val libraries = mapOf("prooflib1" to ("1.0.0" to listOf(proofMixin("ProofLibMixinOne", "proofOne", Neo2612GeneratedMixins.Side.COMMON))),
            "prooflib2" to ("2.0.0" to listOf(proofMixin("ProofLibMixinOne", "proofOne", Neo2612GeneratedMixins.Side.CLIENT),
                proofMixin("ProofLibMixinTwo", "proofTwo", Neo2612GeneratedMixins.Side.SERVER))))
        val jars = mutableMapOf<String, Path>()
        for ((set, value) in libraries) {
            val (version, registered) = value
            val root = temp.resolve(set).createDirectories()
            put(root, "settings.gradle", "rootProject.name = 'prooflib'\n")
            put(root, "build.gradle", "plugins {\n    id 'java'\n}\n\nversion = '$version'\n")
            val mixins = Neo2612GeneratedMixins()
            registered.forEach { mixins.register(root, it) }
            val result = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val generated = mixins.javaSources(root).mapKeys { (file, _) -> root.relativize(file).toString().replace('\\', '/') } +
                listOf("prooflib.properties", "prooflib.mixins.json").associate { name ->
                    "src/main/resources/META-INF/modporter/$name" to root.resolve("src/main/resources/META-INF/modporter/$name").readText()
                }
            out?.let { dir -> generated.forEach { (relative, text) -> put(dir.resolve(set), relative.removePrefix("src/main/"), text) } }
            val jar = temp.resolve("jars/$set.jar").also { it.parent.createDirectories() }
            ZipOutputStream(jar.outputStream()).use { zip ->
                for (name in listOf("prooflib.properties", "prooflib.mixins.json")) {
                    zip.putNextEntry(ZipEntry("META-INF/modporter/$name")); zip.write(generated.getValue("src/main/resources/META-INF/modporter/$name").toByteArray()); zip.closeEntry()
                }
            }
            jars[set] = jar
        }
        assertNotEquals(jars.getValue("prooflib1").readBytes().toList(), jars.getValue("prooflib2").readBytes().toList())
        for ((consumer, set) in listOf("consumera" to "prooflib1", "consumerb" to "prooflib2", "consumerc" to "prooflib2")) {
            val modId = "proof$consumer"
            val base = temp.resolve("catalog-$consumer").createDirectories()
            val jar = base.resolve("maven/org/example/prooflib-port/1.0/prooflib-port-1.0.jar").also { it.parent.createDirectories() }
            jars.getValue(set).copyTo(jar)
            val receipt = put(base, "receipt.json", "{}")
            fun digest(file: Path) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            val catalog = PortCandidateCatalog.load(put(base, "ports.json", """
                {"schemaVersion":1,"candidates":[{"sourceModule":"example:prooflib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example:prooflib-port:1.0",
                 "repository":"maven","sha256":"${digest(jar)}","upstreamUrl":"https://example.invalid/prooflib","sourceRevision":"${"a".repeat(40)}",
                 "license":"MIT","packagePrefixes":["com.modporter.proof.prooflib."],"validationReceipt":"receipt.json","validationReceiptSha256":"${digest(receipt)}"}]}
            """.trimIndent()))
            val root = temp.resolve(consumer).createDirectories()
            put(root, "gradle.properties", "mod_id=$modId\n")
            put(root, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\nlicense=\"MIT\"\n\n[[mods]]\n" +
                "modId=\"$modId\"\nversion=\"1.0.0\"\ndisplayName=\"Mixin guard proof $modId\"\n" +
                "description=\"Synthetic consumer of prooflib (ModPorter library mixin version guard proof, generated output).\"\n\n" +
                "[[dependencies.$modId]]\nmodId=\"neoforge\"\ntype=\"required\"\nversionRange=\"[26.1.2.126,)\"\nordering=\"NONE\"\nside=\"BOTH\"\n")
            val result = Neo2612LibraryMixinGuards(catalog, target) { listOf(ResolvedSourceModule("example", "prooflib", "1.0", jar, "compileClasspath")) }.apply(root)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val generated = result.changes.map { it.file }.distinct().associate { root.relativize(it).toString().replace('\\', '/') to it.readText() }
            assertEquals(setOf("src/main/resources/$modId.prooflib.modporter.mixins.json", "src/main/resources/META-INF/neoforge.mods.toml",
                "src/main/java/com/modporter/generated/$modId/v2612/librarymixins/prooflib/ModporterLibraryMixinGuard.java"), generated.keys)
            out?.let { dir -> generated.forEach { (relative, text) -> put(dir.resolve(consumer), relative.removePrefix("src/main/"), text) } }
        }
    }

    @Test fun `a project without a mod cannot declare linked library mixins`() {
        val (library, _) = libraryPort(listOf("LegacyBlockRemovalMixin"))
        val (catalog, jar) = catalog(library)
        val root = temp.resolve("otherlib").createDirectories().also { put(it, "settings.gradle", "rootProject.name = 'otherlib'\n") }
        assertTrue(guards(catalog, jar).apply(root).errors.any { "no mod of its own" in it })
    }
}

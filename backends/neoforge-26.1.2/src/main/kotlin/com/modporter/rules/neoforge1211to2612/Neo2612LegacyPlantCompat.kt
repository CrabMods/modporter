package com.modporter.rules.neoforge1211to2612

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.*

/**
 * ModPorter's own legacy-plant runtime (`com.modporter.compat:legacy-plant-compat`), the GAMELIBRARY that
 * 0.4.0's Forge 1.20.1 -> NeoForge 1.21.1 conversion builds in the `:modporterLegacyPlantCompat` subproject
 * (`.modporter/legacy-plant-compat`) and Jar-in-Jars into the converted mod.
 *
 * Design: the runtime is a canonical, platform-edition artifact, not a per-project port. Every converted mod
 * embeds the same coordinate with an exact `[v,v]` JarJar range; JarJar 0.5.0 with maven-artifact 3.9.9
 * (NeoForge 26.1.2.126) selects one shared nested JAR when mods agree and refuses differing exact versions,
 * so identity-bearing state (interned PlantType values, adapter registrations) stays in one runtime. The
 * backend therefore ships the 26.1.2 edition's templates and its JAR hash, and this rule only replaces a
 * verified canonical 1.21.1 edition with it:
 *
 * 1. The 0.4.0 request must name the canonical 1.21.1 identity (source hash of ModPorter's own 1.21.1
 *    templates, and the 1.21.1 JAR hash); the subproject's sources, mixin configuration, embedded source
 *    copies and legal materials must be byte-equal to that edition. Anything else fails closed.
 * 2. The 26.1.2 edition keeps the package, API and Forge 1.20.1 behaviour. Its adapters were proven against the
 *    NeoForge 1.21.1.230 and 26.1.2.126 sources: canSustainPlant keeps its TriState signature (TriState moved
 *    to net.minecraft.util); old BushBlock is VegetationBlock and every 26.1.2 mayPlaceOn declarer maps to the
 *    1.21.1 declarer whose Forge 1.20.1 body the library keeps; the old #dirt members are
 *    #substrate_overworld, dead_bush_may_place_on is #sand + #terracotta + that set (supports_dry_vegetation
 *    would add farmland), small_dripleaf_placeable is supports_small_dripleaf; isSolidRender lost its level
 *    and position like Mojang's own MushroomBlock body. Dynamic Trees 1.8.0 (the 26.1.2 pin) keeps every
 *    reflected member and the postRot bytecode of the reviewed 1.7.2 build, so the mushroom-rot mixin target is
 *    unchanged; FML 11 replaced SecureJar with JarContents and names automatic modules after the file, so the
 *    profile proves ownership through the game-layer module location instead of a module name. Its mixin
 *    configuration declares JAVA_25 (sponge-mixin 0.17.4) because the edition is Java 25 bytecode.
 *    26.1.2-only vegetation classes have no Forge 1.20.1 mayPlaceOn body and keep failing closed at runtime.
 * 3. The edition is version `2.0.0-<source hash prefix>`, built by ModDevGradle and NeoForge of the target
 *    profile with Java 25, reproducible archive settings, and verified against the shipped JAR hash. Its
 *    provenance records the 1.21.1 edition it replaces.
 * 4. The owning build keeps its project, jarJar and metadata wiring; only the version and JAR hash in the
 *    metadata patch change. `.modporter/legacy-plant-compat.required` stays the record of the 1.21.1 request;
 *    `legacy-plant-compat-neoforge-26.1.2.properties` records the edition installed here. The 1.20.1 -> 1.21.1
 *    evidence (`legacy-plant-inventory`, `legacy-plant-external-coverage.properties`,
 *    `legacy-migration-source-binding.properties`, `evidence/`) is carried unchanged: it remains evidence of
 *    that conversion and of the 1.21.1 runtime hashes it binds, not of the 26.1.2 JAR.
 */
internal object Neo2612LegacyPlantCompat {
    const val RULE_ID = "neo2612-legacy-plant-runtime"
    const val PACKAGE = "com.modporter.compat.plant.v1"
    const val GROUP = "com.modporter.compat"
    const val ARTIFACT = "legacy-plant-compat"
    const val PACKAGING_VERSION = "2.0.0"
    private const val PROJECT_PATH = ":modporterLegacyPlantCompat"
    private const val RUNTIME_DIR = ".modporter/legacy-plant-compat"
    private const val REQUEST = ".modporter/legacy-plant-compat.required"
    const val EDITION = ".modporter/legacy-plant-compat-neoforge-26.1.2.properties"
    private const val METADATA_MARKER = "modporterLegacyPlantCompatMetadata"
    private const val MIXIN_CONFIG = "modporter-legacy-plant-dt.mixins.json"
    private const val COMPONENT_ROOT = "META-INF/modporter/legacy-plant-compat"
    private const val TEMPLATES = "/rules/neoforge1211to2612/legacy-plant-compat"
    private const val FORGE_RELEASE = "1.20.1-47.1.33"
    private const val FORGE_COMMIT = "30f255d76c4c2e915414a24e6d8aed42f429817e"
    val JAVA_NAMES = listOf("PlantType", "IPlantable", "LegacyPlantSustainer", "LegacyPlantPlacement", "LegacyPlantableAdapter",
        "LegacySoilAdapter", "LegacyPlantPlacementAdapter", "LegacyPlantables", "LegacyPlantAdapterProfile", "ReviewedExternalPlantAdapters",
        "LegacyPlantMixinPlugin", "LegacyPlantMushroomRotCompat", "mixin/LegacyPlantMushroomRotMixin", "mixin/LegacyPlantPluginSentinel")
    private val forgeDerived = setOf("PlantType", "IPlantable", "LegacyPlantables")
    private val dynamicTreesDerived = setOf("LegacyPlantMushroomRotCompat")
    private val materials = linkedMapOf(
        "META-INF/modporter/LICENSE" to ("/META-INF/modporter/LICENSE" to "Apache-2.0 license for ModPorter helper sources"),
        "META-INF/modporter/NOTICE" to ("/compat/legacy-plant-compat-v1.NOTICE" to "ModPorter distribution notice"),
        "META-INF/modporter/third-party/minecraftforge/LICENSE.txt" to
            ("/META-INF/modporter/third-party/minecraftforge/LICENSE.txt" to "LGPL-2.1-only license for Forge-derived sources"),
        "META-INF/modporter/third-party/minecraftforge/README.md" to
            ("/META-INF/modporter/third-party/minecraftforge/README.md" to "Minecraft Forge component notice and pinned provenance"),
        "META-INF/modporter/third-party/dynamictrees/LICENSE" to
            ("/META-INF/modporter/third-party/dynamictrees/LICENSE" to "MIT license for Dynamic Trees-derived sources"),
        "META-INF/modporter/third-party/dynamictrees/README.md" to
            ("/META-INF/modporter/third-party/dynamictrees/README.md" to "Dynamic Trees component notice and pinned provenance")
    )

    /** One runtime edition: expanded sources and resources, identity and version. */
    class Edition(val sourceSha256: String, val jarSha256: String, val version: String, val sources: Map<String, String>, val mixinConfig: String)

    class Plan(val writes: Map<Path, String>, val notes: List<String>, val edition: Edition?)

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) {
        "Missing ModPorter legacy plant runtime material $path"
    }.use { it.readBytes() }

    private fun text(path: String) = resource(path).toString(Charsets.UTF_8).replace("\r\n", "\n")

    /** The canonical closure hash of ModPorter's 0.4.0 runtime identity: sorted names, NUL-separated template bytes. */
    fun sourceHash(javaTemplates: Map<String, String>, mixinTemplate: String): String {
        require(javaTemplates.keys == JAVA_NAMES.toSet()) { "Legacy plant runtime source inventory mismatch" }
        // Java templates are hashed with LF line ends, the resource template as is (ModPorter 0.4.0's algorithm).
        val entries = (javaTemplates.mapValues { it.value.replace("\r\n", "\n") } + ("resource/$MIXIN_CONFIG" to mixinTemplate)).toSortedMap()
        val digest = MessageDigest.getInstance("SHA-256")
        for ((name, content) in entries) {
            digest.update(name.toByteArray(Charsets.UTF_8)); digest.update(0)
            digest.update(content.toByteArray(Charsets.UTF_8)); digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun edition(root: String, jarHash: String, packaging: String): Edition {
        val templates = JAVA_NAMES.associateWith { text("$root/$it.java.template") }
        val mixin = resource("$root/$MIXIN_CONFIG.template").toString(Charsets.UTF_8)
        val sha = sourceHash(templates, mixin)
        fun expand(value: String) = value.replace("@PACKAGE@", PACKAGE).replace("@RUNTIME_SOURCE_SHA256@", sha)
        require(jarHash.matches(Regex("[0-9a-f]{64}"))) { "Malformed legacy plant runtime JAR hash" }
        return Edition(sha, jarHash, "$packaging-${sha.take(16)}", templates.mapValues { expand(it.value) }, expand(mixin))
    }

    /** ModPorter 0.4.0's canonical NeoForge 1.21.1 edition, from the templates and hash this distribution ships. */
    val neoforge1211: Edition by lazy { edition("/compat", text("/compat/legacy-plant-compat-v1.jar.sha256").trim(), "1.0.2") }

    /** The NeoForge 26.1.2 edition this backend ships. */
    val neoforge2612: Edition by lazy {
        edition(TEMPLATES, text("/rules/neoforge1211to2612/legacy-plant-compat-26.1.2.jar.sha256").trim(), PACKAGING_VERSION)
    }

    private fun properties(file: Path) = file.readText().lineSequence().filter { '=' in it && !it.startsWith("#") }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    /**
     * Replace a verified canonical 1.21.1 runtime by the 26.1.2 edition. [owningBuild] is the owning module's
     * build script after the other build migrations. Returns nothing when the project has no such runtime.
     */
    fun plan(root: Path, module: Path, owningBuild: Pair<Path, String>?, modDevVersion: String, neoForgeVersion: String, javaRelease: Int): Plan {
        val requests = listOf(root.resolve(REQUEST), module.resolve(REQUEST)).distinct().filter { it.isRegularFile() }
        val runtimes = listOf(root.resolve(RUNTIME_DIR), module.resolve(RUNTIME_DIR)).distinct().filter { it.isDirectory() }
        val settings = listOf("settings.gradle", "settings.gradle.kts").map { root.resolve(it) }.filter { it.isRegularFile() }
        val included = settings.any { it.readText().contains(PROJECT_PATH) }
        if (requests.isEmpty() && runtimes.isEmpty() && !included) return Plan(emptyMap(), emptyList(), null)
        require(requests.size == 1 && runtimes.size == 1) { "The ModPorter legacy plant runtime needs exactly one request and one $RUNTIME_DIR subproject" }
        val request = properties(requests.single())
        val runtime = runtimes.single()
        require(included && settings.any { it.readText().contains(RUNTIME_DIR) }) { "settings do not include $PROJECT_PATH from $RUNTIME_DIR" }
        val old = neoforge1211
        val new = neoforge2612
        require(request["schema"] == "legacy-plant-runtime-request-v1" && request["package"] == PACKAGE) { "Unknown legacy plant runtime request" }
        require(request["sourceSha256"] == old.sourceSha256 && request["jarSha256"] == old.jarSha256) {
            "The legacy plant runtime request is not ModPorter's canonical 1.21.1 edition (source ${request["sourceSha256"]}, jar ${request["jarSha256"]})"
        }
        val editionFile = runtime.parent.resolve(EDITION.substringAfterLast('/'))
        val installed = if (editionFile.isRegularFile()) properties(editionFile) else null
        val current = if (installed != null) {
            require(installed["sourceSha256"] == new.sourceSha256 && installed["jarSha256"] == new.jarSha256) {
                "$EDITION names another legacy plant runtime edition"
            }
            new
        } else old

        // The subproject must be exactly the canonical edition it claims to be.
        val expectedFiles = linkedMapOf<String, String?>()
        for ((name, source) in current.sources) {
            expectedFiles["src/main/java/${PACKAGE.replace('.', '/')}/$name.java"] = source
            expectedFiles["src/main/resources/$COMPONENT_ROOT/sources/${PACKAGE.replace('.', '/')}/$name.java"] = source
        }
        expectedFiles["src/main/resources/$MIXIN_CONFIG"] = current.mixinConfig
        materials.forEach { (path, source) -> expectedFiles["src/main/resources/$path"] = text(source.first) }
        listOf("build.gradle", "src/main/resources/$COMPONENT_ROOT/build.gradle.recipe", "src/main/resources/$COMPONENT_ROOT/BUILD.md",
            "src/main/resources/$COMPONENT_ROOT/provenance.json").forEach { expectedFiles[it] = null }
        val actual = Files.walk(runtime).use { paths ->
            paths.filter { it.isRegularFile() }.map { runtime.relativize(it).toString().replace('\\', '/') }
                .filter { !it.startsWith("build/") && !it.startsWith(".gradle/") }.toList()
        }.toSet()
        require(actual == expectedFiles.keys) {
            "The legacy plant runtime subproject has unexpected files: " + ((actual - expectedFiles.keys) + (expectedFiles.keys - actual).map { "missing $it" }).sorted()
        }
        for ((path, content) in expectedFiles) {
            if (content == null) continue
            require(runtime.resolve(path).readText().replace("\r\n", "\n") == content) { "Modified legacy plant runtime file $RUNTIME_DIR/$path" }
        }
        val build = runtime.resolve("build.gradle").readText()
        require(build.contains("version = '${current.version}'") && build.contains(current.jarSha256)) {
            "The legacy plant runtime build does not pin ${current.version} and its JAR hash"
        }
        require(runtime.resolve("src/main/resources/$COMPONENT_ROOT/provenance.json").readText().contains("\"templateSourceSha\": \"${current.sourceSha256}\"")) {
            "The legacy plant runtime provenance does not bind source ${current.sourceSha256}"
        }

        // The owning build's metadata patch pins the edition's version (three times) and JAR hash (once).
        val writes = linkedMapOf<Path, String>()
        val (buildFile, buildText) = requireNotNull(owningBuild) { "The legacy plant runtime needs its owning module build script" }
        require(buildText.lines().count { METADATA_MARKER in it } == 1 && Regex(Regex.escape(PROJECT_PATH)).findAll(buildText).count() == 2) {
            "The owning build's legacy plant runtime wiring is not ModPorter's canonical installation"
        }
        require(Regex(Regex.escape(current.version)).findAll(buildText).count() == 3 && Regex(current.jarSha256).findAll(buildText).count() == 1) {
            "The owning build's legacy plant JarJar metadata does not pin ${current.version}"
        }
        if (current === new) return Plan(emptyMap(), listOf("legacy plant runtime ${new.version} (NeoForge 26.1.2 edition) already installed"), new)
        writes[buildFile] = buildText.replace(old.version, new.version).replace(old.jarSha256, new.jarSha256)

        val recipe = recipe(new.version, modDevVersion, neoForgeVersion, javaRelease)
        for ((name, source) in new.sources) {
            writes[runtime.resolve("src/main/java/${PACKAGE.replace('.', '/')}/$name.java")] = source
            writes[runtime.resolve("src/main/resources/$COMPONENT_ROOT/sources/${PACKAGE.replace('.', '/')}/$name.java")] = source
        }
        writes[runtime.resolve("src/main/resources/$MIXIN_CONFIG")] = new.mixinConfig
        val materialTexts = materials.mapValues { (_, source) -> text(source.first) }
        materialTexts.forEach { (path, content) -> writes[runtime.resolve("src/main/resources/$path")] = content }
        val instructions = instructions(new.version, javaRelease)
        writes[runtime.resolve("src/main/resources/$COMPONENT_ROOT/build.gradle.recipe")] = recipe
        writes[runtime.resolve("src/main/resources/$COMPONENT_ROOT/BUILD.md")] = instructions
        writes[runtime.resolve("src/main/resources/$COMPONENT_ROOT/provenance.json")] =
            provenance(new, old, recipe, instructions, materialTexts, modDevVersion, neoForgeVersion, javaRelease)
        writes[runtime.resolve("build.gradle")] = recipe.trimEnd() + "\n\n" + """
            tasks.named('jar', Jar).configure {
                doLast {
                    def digest = java.security.MessageDigest.getInstance('SHA-256')
                        .digest(archiveFile.get().asFile.bytes).encodeHex().toString()
                    if (digest != '${new.jarSha256}') {
                        throw new GradleException('Canonical legacy plant runtime JAR hash changed: ' + digest)
                    }
                }
            }
        """.trimIndent() + "\n"
        writes[editionFile] = listOf(
            "schema=legacy-plant-runtime-edition-v1", "platform=neoforge@26.1.2", "package=$PACKAGE", "version=${new.version}",
            "sourceSha256=${new.sourceSha256}", "jarSha256=${new.jarSha256}", "replacesVersion=${old.version}",
            "replacesSourceSha256=${old.sourceSha256}", "replacesJarSha256=${old.jarSha256}"
        ).joinToString("\n", postfix = "\n")
        return Plan(writes, listOf(
            "`$GROUP:$ARTIFACT` ${old.version} (NeoForge 1.21.1, JAR ${old.jarSha256}) replaced by its NeoForge 26.1.2 edition ${new.version} " +
                "(source ${new.sourceSha256}, JAR ${new.jarSha256}; ModDevGradle $modDevVersion, NeoForge $neoForgeVersion, Java $javaRelease); " +
                "JarJar keeps the exact range [${new.version},${new.version}]",
            "the 1.20.1 -> 1.21.1 evidence under .modporter (inventory, external coverage, source binding, evidence) is carried unchanged; " +
                "$EDITION records the installed edition"
        ), new)
    }

    fun recipe(version: String, modDevVersion: String, neoForgeVersion: String, javaRelease: Int): String = """
        plugins {
            id 'java-library'
            id 'net.neoforged.moddev' version '$modDevVersion'
        }

        group = '$GROUP'
        version = '$version'

        base {
            archivesName = '$ARTIFACT'
        }

        configurations.named('apiElements') {
            outgoing.capability('$GROUP:$ARTIFACT:$version')
        }

        configurations.named('runtimeElements') {
            outgoing.capability('$GROUP:$ARTIFACT:$version')
        }

        java {
            toolchain {
                languageVersion = JavaLanguageVersion.of($javaRelease)
            }
        }

        neoForge {
            version = '$neoForgeVersion'
        }

        tasks.withType(AbstractArchiveTask).configureEach {
            preserveFileTimestamps = false
            reproducibleFileOrder = true
        }

        tasks.named('jar', Jar).configure {
            manifest {
                attributes(
                    'Automatic-Module-Name': '$PACKAGE',
                    'FMLModType': 'GAMELIBRARY',
                    'MixinConfigs': '$MIXIN_CONFIG'
                )
            }
        }
    """.trimIndent() + "\n"

    private fun instructions(version: String, javaRelease: Int) = """
        # Rebuilding the shared legacy-plant runtime (NeoForge 26.1.2 edition)

        This archive contains every expanded Java source, every runtime resource, and every
        required legal material used to build `$GROUP:$ARTIFACT:$version`.

        1. Create an empty Gradle project.
        2. Copy each provenance `sources[].embeddedPath` entry to its matching
           `sources[].generatedPath` entry.
        3. Keep every `sources[].embeddedPath`, every `runtimeResources[].path`, every
           `materials[].path`, and `provenance.json` beneath `src/main/resources/` at
           the same archive path.
        4. Also save the embedded `build.gradle.recipe` as the project `build.gradle`.
        5. Run `gradle --no-daemon --no-build-cache clean jar` with JDK $javaRelease.

        The recipe pins ModDevGradle and NeoForge, disables archive timestamps,
        and uses reproducible archive ordering. It intentionally contains no
        expected output JAR hash because embedding that hash would be circular.
    """.trimIndent() + "\n"

    private fun provenance(new: Edition, old: Edition, recipe: String, instructions: String, materials: Map<String, String>,
        modDevVersion: String, neoForgeVersion: String, javaRelease: Int): String {
        fun json(value: String) = buildString {
            append('"')
            value.forEach { c -> when (c) { '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); else -> append(c) } }
            append('"')
        }
        fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val packagePath = PACKAGE.replace('.', '/')
        val sources = new.sources.toSortedMap().map { (name, content) ->
            val (license, origin) = when (name) { in forgeDerived -> "LGPL-2.1-only" to "MinecraftForge"; in dynamicTreesDerived -> "MIT" to "DynamicTrees"; else -> "Apache-2.0" to "ModPorter" }
            "    {\n      \"name\": ${json(name)},\n      \"generatedPath\": ${json("src/main/java/$packagePath/$name.java")},\n" +
                "      \"embeddedPath\": ${json("$COMPONENT_ROOT/sources/$packagePath/$name.java")},\n      \"sha256\": ${json(sha(content))},\n" +
                "      \"license\": ${json(license)},\n      \"origin\": ${json(origin)}\n    }"
        }.joinToString(",\n")
        val allMaterials = materials + mapOf("$COMPONENT_ROOT/build.gradle.recipe" to recipe, "$COMPONENT_ROOT/BUILD.md" to instructions)
        val materialEntries = allMaterials.toSortedMap().map { (path, content) ->
            "    {\n      \"path\": ${json(path)},\n      \"sha256\": ${json(sha(content))}\n    }"
        }.joinToString(",\n")
        return """
            |{
            |  "schemaVersion": 2,
            |  "component": ${json("$GROUP:$ARTIFACT")},
            |  "platform": "neoforge@26.1.2",
            |  "packagingVersion": ${json(PACKAGING_VERSION)},
            |  "runtimeVersion": ${json(new.version)},
            |  "templateSourceSha": ${json(new.sourceSha256)},
            |  "build": { "modDevGradle": ${json(modDevVersion)}, "neoForge": ${json(neoForgeVersion)}, "java": $javaRelease },
            |  "replaces": { "platform": "neoforge@1.21.1", "runtimeVersion": ${json(old.version)}, "templateSourceSha": ${json(old.sourceSha256)}, "jarSha256": ${json(old.jarSha256)} },
            |  "forgeRelease": ${json(FORGE_RELEASE)},
            |  "forgeCommit": ${json(FORGE_COMMIT)},
            |  "licenseClassification": "per-file",
            |  "sources": [
            |$sources
            |  ],
            |  "runtimeResources": [
            |    {
            |      "path": ${json(MIXIN_CONFIG)},
            |      "sha256": ${json(sha(new.mixinConfig))},
            |      "role": "Mixin configuration for the reviewed Dynamic Trees compatibility consumer"
            |    }
            |  ],
            |  "materials": [
            |$materialEntries
            |  ]
            |}
        """.trimMargin() + "\n"
    }
}

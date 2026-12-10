package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.PassResult
import com.modporter.rules.backport.effects.CanonicalRuntimeArtifact
import com.modporter.rules.backport.effects.SharedEffectResourcePlan
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Binds a proved command call site and its canonical versioned nested runtime as one Forge
 * resource pass. It never fabricates a target effect type, drops a function, or edits final JARs.
 */
internal object Forge1192SharedEffectResources : PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 shared indefinite-effect resources"
    override val order = 54
    private const val RULE = "forge1192-shared-indefinite-effect"
    private const val RELEASE_ENV = "MODPORTER_FORGE1192_EFFECT_RUNTIME_JAR"
    private const val RELEASE_RESOURCE = "/compat/effects/forge1192/effect-runtime-forge1192-1.0.1.jar"
    private const val RELEASE_SIZE = 14409L
    private const val DYNAMIC_DIR = ".modporter/forge1192-effect-runtime"
    private const val DYNAMIC_SCRIPT = "$DYNAMIC_DIR/jarjar.gradle"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) = run(projectDir, false, precedingResults)

    private val expectedRow = buildJsonObject {
        put("identifier", buildJsonObject {
            put("group", SharedEffectResourcePlan.GROUP)
            put("artifact", SharedEffectResourcePlan.ARTIFACT)
        })
        put("version", buildJsonObject {
            put("range", "[" + SharedEffectResourcePlan.VERSION + "]")
            put("artifactVersion", SharedEffectResourcePlan.VERSION)
        })
        put("path", SharedEffectResourcePlan.NESTED_PATH)
        put("isObfuscated", true)
    }

    private fun run(projectDir: Path, write: Boolean, prior: List<PassResult> = emptyList()): PassResult {
        return try {
            val root = projectDir.resolve("src/main/resources")
            verifyNoLink(projectDir, root)
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
            val inputs = Files.walk(root.resolve("data").takeIf { Files.isDirectory(it, NOFOLLOW_LINKS) } ?: root, 64)
                .use { entries ->
                    entries.filter { f ->
                        Files.isRegularFile(f, NOFOLLOW_LINKS) && SharedEffectResourcePlan.isFunctionPath(relative(root, f))
                    }.sorted().toList().associate { relative(root, it) to Files.readString(it) }
                }
            val plan = SharedEffectResourcePlan.inspect(inputs, ::releaseJar)
            if (plan.errors().isNotEmpty()) return PassResult(name, emptyList(), errors = plan.errors())
            if (!plan.required()) return PassResult(name, emptyList())

            // A native ForgeGradle JarJar task and static metadata are distinct producers.
            // Keep active authored JarJar metadata/dependencies under the native task.
            val dynamicJarJar = Regex("""\bjarJar\s*(?:[.(\{]|['"])""")
            val dynamicTaskRef = Regex("""\b(?:named|getByName|register)\s*\(\s*['"]jarJar['"]""")
            val buildScripts = listOf(projectDir.resolve("build.gradle"), projectDir.resolve("build.gradle.kts"))
            buildScripts.forEach { verifyNoLink(projectDir, it) }
            val active = buildScripts.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.map { file ->
                val source = Forge1192HistoricalBuildDispatch.preview(file,prior).lineSequence().filterNot {
                    it.trimStart().startsWith("//")
                }.joinToString("\n")
                file to source
            }.filter { (_, source) ->
                dynamicJarJar.containsMatchIn(source) || dynamicTaskRef.containsMatchIn(source) || source.contains(DYNAMIC_SCRIPT)
            }
            require(active.size <= 1) { "Multiple owning Gradle JarJar entry points" }
            if (active.isNotEmpty()) {
                return bindNativeJarJar(projectDir, root, active.single().first, plan, write, prior)
            }

            val embedded = root.resolve(SharedEffectResourcePlan.NESTED_PATH)
            val metadata = root.resolve("META-INF/jarjar/metadata.json")
            verifyNoLink(root, embedded)
            verifyNoLink(root, metadata)
            val oldMetadata = if (Files.exists(metadata, NOFOLLOW_LINKS)) {
                require(Files.isRegularFile(metadata, NOFOLLOW_LINKS)) { "Jar-in-Jar metadata is not a file" }
                Files.readString(metadata)
            } else null
            val editedMetadata = bindMetadata(oldMetadata)
            val bytes = requireNotNull(plan.artifact())
            val hasBinary = Files.exists(embedded, NOFOLLOW_LINKS)
            if (hasBinary) {
                require(Files.isRegularFile(embedded, NOFOLLOW_LINKS) && Files.size(embedded) == RELEASE_SIZE &&
                    Files.readAllBytes(embedded).contentEquals(bytes)) {
                    "Existing shared runtime file has a different versioned digest: " + SharedEffectResourcePlan.NESTED_PATH
                }
            }

            val changes = mutableListOf<Change>()
            if (!hasBinary) changes += Change(embedded, 1, "Stage the exact versioned shared effect runtime",
                "", SharedEffectResourcePlan.SHA256, Confidence.HIGH, RULE)
            if (editedMetadata != oldMetadata) changes += Change(metadata, 1, "Bind the exact canonical Forge Jar-in-Jar runtime",
                oldMetadata.orEmpty(), editedMetadata, Confidence.HIGH, RULE)
            for (edit in plan.rewrites()) {
                val file = root.resolve(edit.path())
                verifyNoLink(root, file)
                for (row in edit.lines()) {
                    changes += Change(file, row.number(), "Port the proved indefinite effect invocation",
                        row.before(), row.after(), Confidence.HIGH, RULE)
                }
            }
            if (write) {
                // Install support before changing commands, so an interrupted pass cannot
                // leave a rewritten function without the exact versioned runtime.
                if (!hasBinary) store(embedded, bytes)
                if (editedMetadata != oldMetadata) store(metadata, editedMetadata.toByteArray(Charsets.UTF_8))
                for (edit in plan.rewrites()) store(root.resolve(edit.path()), edit.content().toByteArray(Charsets.UTF_8))
            }
            PassResult(name, changes)
        } catch (e: IOException) {
            PassResult(name, emptyList(), errors = listOf("Cannot bind the shared effect runtime safely: ${e.message}"))
        } catch (e: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf("Cannot bind the shared effect runtime safely: ${e.message}"))
        }
    }

    private fun bindNativeJarJar(projectDir: Path, root: Path, owner: Path,
                                 plan: SharedEffectResourcePlan.Plan, write: Boolean, prior: List<PassResult>): PassResult {
        val oldBuild = Forge1192HistoricalBuildDispatch.preview(owner,prior)
        val forgePluginApply = Regex("""\b(?:id\s*\(?\s*|plugin\s*[:=]\s*)['"]net\.minecraftforge\.gradle['"]""")
        require(forgePluginApply.containsMatchIn(oldBuild.lineSequence().filterNot {
            it.trimStart().startsWith("//")
        }.joinToString("\n"))) {
            "Native JarJar owner is not bound to actual ForgeGradle; port the owning build before adding the runtime"
        }
        require(!Regex("""\bjarJar\.disable\s*\(""").containsMatchIn(oldBuild)) {
            "Author disabled ForgeGradle JarJar; select the actual produced artifact before adding the runtime"
        }
        // Avoid native producer/static source collisions. No existing metadata is silently removed.
        val existingStatic = root.resolve("META-INF/jarjar/metadata.json")
        verifyNoLink(root, existingStatic)
        require(!Files.exists(existingStatic, NOFOLLOW_LINKS)) {
            "Native JarJar and independent source metadata overlap; reviewed merge required"
        }
        val path = projectDir.resolve(DYNAMIC_DIR)
        val releasePrefix = "maven/com/modporter/compat/effect-runtime-forge1192/${SharedEffectResourcePlan.VERSION}/"
        val archiveName = "effect-runtime-forge1192-${SharedEffectResourcePlan.VERSION}"
        val jar = path.resolve(releasePrefix + archiveName + ".jar")
        val pom = path.resolve(releasePrefix + archiveName + ".pom")
        val pomBytes = """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion><groupId>${SharedEffectResourcePlan.GROUP}</groupId>
              <artifactId>${SharedEffectResourcePlan.ARTIFACT}</artifactId><version>${SharedEffectResourcePlan.VERSION}</version>
              <packaging>jar</packaging>
            </project>
        """.trimIndent().plus("\n").toByteArray(Charsets.UTF_8)
        val scriptPath = projectDir.resolve(DYNAMIC_SCRIPT)
        val application = if (owner.fileName.toString().endsWith(".kts")) {
            "apply(from = \"$DYNAMIC_SCRIPT\")"
        } else "apply from: '$DYNAMIC_SCRIPT'"
        val ending = if ("\r\n" in oldBuild) "\r\n" else "\n"
        val updatedBuild = if (DYNAMIC_SCRIPT in oldBuild) {
            require(oldBuild.lineSequence().count { it.trim() == application } == 1 &&
                Regex(Regex.escape(DYNAMIC_SCRIPT)).findAll(oldBuild).count() == 1) {
                "Shared runtime Gradle include was modified"
            }
            oldBuild
        } else oldBuild + (if (oldBuild.endsWith(ending)) ending else ending + ending) + application + ending
        val owned = linkedMapOf(
            jar to requireNotNull(plan.artifact()),
            pom to pomBytes,
            scriptPath to nativeJarJarScript().toByteArray(Charsets.UTF_8)
        )
        for ((target, bytes) in owned) {
            verifyNoLink(projectDir, target)
            if (Files.exists(target, NOFOLLOW_LINKS)) {
                require(Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.size(target) == bytes.size.toLong() &&
                    Files.readAllBytes(target).contentEquals(bytes)) {
                    "Existing shared runtime Gradle input differs: " + relative(projectDir,target)
                }
            }
        }
        val changes = mutableListOf<Change>()
        for ((target, bytes) in owned) if (!Files.exists(target, NOFOLLOW_LINKS)) {
            changes += Change(target, 1, "Stage audited ForgeGradle JarJar input", "",
                if (target == jar) SharedEffectResourcePlan.SHA256 else bytes.toString(Charsets.UTF_8),
                Confidence.HIGH, RULE)
        }
        if (updatedBuild != oldBuild) changes += Change(owner, oldBuild.lineSequence().count(),
            "Bind the native ForgeGradle JarJar task to the exact shared runtime", "", application,
            Confidence.HIGH, RULE)
        for (edit in plan.rewrites()) {
            val file = root.resolve(edit.path())
            verifyNoLink(root, file)
            for (row in edit.lines()) changes += Change(file, row.number(), "Port the proved indefinite effect invocation",
                row.before(), row.after(), Confidence.HIGH, RULE)
        }
        if (write) {
            for ((target, bytes) in owned) if (!Files.exists(target, NOFOLLOW_LINKS)) store(target, bytes)
            if (updatedBuild != oldBuild) store(owner, updatedBuild.toByteArray(Charsets.UTF_8))
            for (edit in plan.rewrites()) store(root.resolve(edit.path()), edit.content().toByteArray(Charsets.UTF_8))
        }
        return PassResult(name, changes)
    }

    private fun nativeJarJarScript(): String = """
        // Generated by ModPorter; canonical read-only local Maven input and native ForgeGradle JarJar.
        import java.security.MessageDigest
        import java.util.zip.ZipFile
        import groovy.json.JsonSlurper
        import org.gradle.api.GradleException

        def effectGroup = '${SharedEffectResourcePlan.GROUP}'
        def effectArtifact = '${SharedEffectResourcePlan.ARTIFACT}'
        def effectVersion = '${SharedEffectResourcePlan.VERSION}'
        def effectSha = '${SharedEffectResourcePlan.SHA256}'
        def effectMaven = project.file('$DYNAMIC_DIR/maven')
        def sha = { byte[] bytes -> MessageDigest.getInstance('SHA-256').digest(bytes).encodeHex().toString() }
        def effectPinnedJar = new File(effectMaven, effectGroup.replace('.', '/') + '/' +
            effectArtifact + '/' + effectVersion + '/' + effectArtifact + '-' + effectVersion + '.jar')
        if (!effectPinnedJar.isFile() || sha(effectPinnedJar.bytes) != effectSha) {
            throw new GradleException('Invalid canonical ModPorter Forge effect runtime digest')
        }
        if (!plugins.hasPlugin('net.minecraftforge.gradle')) {
            throw new GradleException('ForgeGradle is not active for the exact native JarJar owner')
        }
        repositories {
            exclusiveContent {
                forRepository {
                    maven {
                        name = 'ModPorterPinnedForge1192EffectRuntime'
                        url = effectMaven.toURI()
                    }
                }
                filter { includeModule(effectGroup, effectArtifact) }
            }
        }
        def existing = configurations.getByName('jarJar').allDependencies.findAll {
            it.group == effectGroup && it.name == effectArtifact
        }
        if (!existing.isEmpty()) throw new GradleException('Conflicting authored ModPorter runtime dependency')
        def dependency = dependencies.add('jarJar', effectGroup + ':' + effectArtifact + ':' + effectVersion) {
            transitive = false
        }
        def jj = extensions.getByName('jarJar')
        jj.enable()  // Native ForgeGradle 6 creates the task disabled; its API honors an explicit disable.
        jj.ranged(dependency, '[' + effectVersion + ']')
        jj.pin(dependency, effectVersion)
        def proveCanonical = { File consumer ->
            new ZipFile(consumer).withCloseable { archive ->
                def metadataEntries = Collections.list(archive.entries()).findAll { it.name == 'META-INF/jarjar/metadata.json' }
                if (metadataEntries.size() != 1) throw new GradleException('Expected one native Forge JarJar manifest')
                def manifest = archive.getInputStream(metadataEntries[0]).withCloseable {
                    new JsonSlurper().parse(it)
                }
                def rows = manifest.jars.findAll { it.identifier.group == effectGroup && it.identifier.artifact == effectArtifact }
                if (rows.size() != 1) throw new GradleException('Expected one canonical ModPorter Forge effect runtime entry')
                def row = rows[0]
                def exact = '[' + effectVersion + ']'
                def normalized = '[' + effectVersion + ',' + effectVersion + ']'
                if (row.version.artifactVersion != effectVersion || !(row.version.range in [exact, normalized])) {
                    throw new GradleException('Shared runtime jarJar selected an incompatible version')
                }
                def artifacts = Collections.list(archive.entries()).findAll { it.name == row.path }
                if (artifacts.size() != 1 || !row.path.startsWith('META-INF/jarjar/') ||
                    archive.getInputStream(artifacts[0]).withCloseable { sha(it.bytes) } != effectSha) {
                    throw new GradleException('Shared runtime nested bytes differ from the canonical release')
                }
            }
        }
        tasks.named('jarJar').configure { nativeTask ->
            doLast { proveCanonical(nativeTask.archiveFile.get().asFile) }
        }
        tasks.matching { it.name == 'reobfJarJar' }.configureEach {
            doLast { proveCanonical(tasks.named('jarJar').get().archiveFile.get().asFile) }
        }
    """.trimIndent() + "\n"

    private fun bindMetadata(source: String?): String {
        val parsed = source?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
        val jars = if (source != null) {
            requireNotNull(parsed["jars"] as? JsonArray) { "Existing Forge Jar-in-Jar metadata has no jars array" }
        } else JsonArray(emptyList())
        val relevant = jars.filter { item ->
            val row = item.jsonObject
            val id = requireNotNull(row["identifier"]).jsonObject
            val group = requireNotNull(id["group"]).jsonPrimitive.content
            val artifact = requireNotNull(id["artifact"]).jsonPrimitive.content
            val path = requireNotNull(row["path"]).jsonPrimitive.content
            requireNotNull(row["version"]).jsonObject
            (group == SharedEffectResourcePlan.GROUP && artifact == SharedEffectResourcePlan.ARTIFACT) ||
                path == SharedEffectResourcePlan.NESTED_PATH
        }
        require(relevant.isEmpty() || relevant.size == 1 && relevant.single() == expectedRow) {
            "Conflicting runtime coordinate, path, range or version in existing Forge Jar-in-Jar metadata"
        }
        if (relevant.isNotEmpty()) return checkNotNull(source)
        return JsonObject(parsed + ("jars" to JsonArray(jars + expectedRow))).toString() + "\n"
    }

    private fun releaseJar(): ByteArray {
        val external = System.getenv(RELEASE_ENV)?.takeIf { it.isNotBlank() }
        val bytes = if (external != null) {
            val file = Path.of(external)
            require(Files.isRegularFile(file, NOFOLLOW_LINKS) && Files.size(file) == RELEASE_SIZE) {
                "Resolved canonical effect runtime is not a regular ${RELEASE_SIZE}-byte file"
            }
            Files.readAllBytes(file)
        } else {
            requireNotNull(javaClass.getResourceAsStream(RELEASE_RESOURCE)) {
                "Missing pinned shared runtime; resolve the exact artifact first (${RELEASE_ENV})"
            }.use { it.readNBytes(RELEASE_SIZE.toInt()+1) }
        }
        require(bytes.size.toLong() == RELEASE_SIZE) { "Invalid canonical shared runtime size" }
        return CanonicalRuntimeArtifact.verifiedCopy(bytes, SharedEffectResourcePlan.SHA256)
    }

    private fun verifyNoLink(base: Path, leaf: Path) {
        var p = base
        require(!Files.isSymbolicLink(p)) { "Symlinked input root: $p" }
        for (part in base.relativize(leaf)) {
            p = p.resolve(part)
            require(!Files.isSymbolicLink(p)) { "Symlinked migration path: $p" }
        }
    }
    private fun relative(base: Path, other: Path): String = base.relativize(other).joinToString("/")
    private fun store(file: Path, bytes: ByteArray) {
        Files.createDirectories(file.parent)
        val temporary = Files.createTempFile(file.parent, ".modporter-effect-", ".pending")
        try {
            Files.write(temporary, bytes)
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}

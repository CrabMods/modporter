package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.*
import com.modporter.platforms.SourceMask
import com.modporter.routes.MigrationContext
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.nio.file.Path
import kotlin.io.path.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** NeoGradle userdev builds keep their plugin; the data names the version and DSL changes that build 26.1.2. */
@Serializable
internal data class NeoGradleProfile(
    val target: String,
    val plugin: String,
    val version: String,
    val evidence: List<String>,
    val runRenames: Map<String, String>,
    val removedPropertyPrefixes: List<String>,
    val runtimeDuplicate: NeoGradleRuntimeDuplicate
)

@Serializable
internal data class NeoGradleRuntimeDuplicate(val file: String, val container: String, val entry: String, val sha256: String)

/** Build changes belong to this exact platform edge, not to the Forge migration implementation. */
class Neo2612BuildPass(
    private val context: MigrationContext,
    candidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
    /** The NeoForge version the source build resolved, when the source classpath pass ran. */
    private val sourceLoaderVersion: () -> String? = { null },
    /** Module identities of the resolved 1.21.1 artifacts: the evidence for dependencies without a 26.1.2 build. */
    private val sourceModules: () -> List<ResolvedSourceModule> = { emptyList() },
    /** Receives the carried data generator outputs for the provenance record. */
    private val carriedOutputs: Neo2612CarriedOutputs = Neo2612CarriedOutputs(),
    /** Source roots proven by the selected loader's actual compileJava inputs. */
    private val sourceJavaRoots: () -> List<Path> = { emptyList() }
) : ProjectScopedPass {
    private val dependencies = Neo2612Dependencies(context.target.coordinate, candidates)
    private val neoGradle = Json { ignoreUnknownKeys = false }.decodeFromString<NeoGradleProfile>(
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/neogradle.json")).bufferedReader().use { it.readText() }
    ).also {
        require(it.target == context.target.platform && it.evidence.all { url -> url.startsWith("https://") })
        val copy = it.runtimeDuplicate
        require(listOf(copy.file, copy.container).all { name -> name.matches(Regex("[a-zA-Z0-9_.-]+\\.jar")) } &&
            copy.entry == "META-INF/jarjar/${copy.file}" && copy.sha256.matches(Regex("[0-9a-f]{64}")))
    }
    override val name = "NeoForge 26.1.2 build"
    override val order = 0
    override val migratesBuildRoot = true
    init {
        require(context.source.platform == "neoforge@1.21.1" && context.target.platform == "neoforge@26.1.2")
    }

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun process(root: Path, write: Boolean): PassResult {
        val profile = context.target
        val changes = mutableListOf<Change>()
        val edits = linkedMapOf<Path, String>()
        val errors = mutableListOf<String>()
        val deletions = linkedSetOf<Path>()
        val notes = mutableListOf<ReportNote>()
        var dependencyPlanCarried = emptyList<Neo2612CarriedOutputs.Output>()
        fun edit(file: Path, transform: (String) -> String) {
            if (!file.isRegularFile()) return
            val before = edits[file] ?: file.readText()
            val after = transform(before)
            if (before == after) return
            edits[file] = after
            changes += Change(file, 1, "Migrate build settings to ${profile.platform}", before, after,
                Confidence.HIGH, "neo2612-build-profile")
        }
        fun wireNeoGradleRuntime(dir: Path, script: String, kotlinDsl: Boolean): String {
            if (!usesNeoGradle(script)) return script
            val scriptPath = "gradle/modporter-neogradle-runtime.gradle"
            val file = dir.resolve(scriptPath)
            val text = neoGradleRuntimeScript()
            require(!file.exists() || file.readText() == text) { "NeoGradle runtime support conflicts with input: $file" }
            if (!file.exists() && file !in edits) {
                edits[file] = text
                changes += Change(file, 1, "Use NeoForge's pinned nested runtime library once", "", text,
                    Confidence.HIGH, "neo2612-neogradle-runtime")
            }
            val apply = if (kotlinDsl) "apply(from = file(\"$scriptPath\"))" else "apply from: file('$scriptPath')"
            return if (script.lineSequence().any { it.trim() == apply }) script else script.trimEnd() + "\n\n$apply\n"
        }
        fun wireXaeroCompileView(dir: Path, script: String, kotlinDsl: Boolean): String {
            val scriptPath = Neo2612XaeroWorldMap.BUILD_SCRIPT
            val file = dir.resolve(scriptPath)
            val text = Neo2612XaeroWorldMap.buildScript()
            require(!file.exists() || file.readText() == text) { "Xaero compile input support conflicts with input: $file" }
            if (!file.exists() && file !in edits) {
                edits[file] = text
                changes += Change(file, 1, "Expose the pinned nested XaeroLib to javac", "", text,
                    Confidence.HIGH, "neo2612-xaero-compile")
            }
            val apply = if (kotlinDsl) "apply(from = file(\"$scriptPath\"))" else "apply from: file('$scriptPath')"
            return if (script.lineSequence().any { it.trim() == apply }) script else script.trimEnd() + "\n\n$apply\n"
        }
        fun wireCatnipSides(dir: Path, script: String, ponderVersion: String?): String {
            val build = bundleCatnipWithSides(script, ponderVersion)
            if (build == script) return script
            val file = dir.resolve(CATNIP_SCRIPT)
            val content = catnipSideScript()
            require(!file.exists() || file.readText() == content) { "Catnip mixin packaging conflicts with input: $file" }
            if (!file.exists()) {
                edits[file] = content
                changes += Change(file, 1, "Package Ponder's pinned Catnip dependency with client mixin sides", "", content,
                    Confidence.HIGH, "neo2612-catnip-bundle")
            }
            return build
        }
        try {
            val modules = listOf(root, GradleModLayout.modModule(root)).distinct()
            require(modules.any { dir -> listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).exists() } }) {
                "No supported Gradle build script found"
            }
            // Dependency decisions read the original scripts, properties and sources before anything is rewritten.
            val dependencyPlan = dependencies.plan(root, modules, GradleModLayout.modModule(root), { blocks(it, listOf("dependencies")) },
                sourceModules(), managedProperties(modules))
            errors += dependencyPlan.errors
            modules.forEach { dir ->
                listOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts").forEach { name ->
                    edit(dir.resolve(name)) { script ->
                        val staged = if (name.startsWith("build.")) dependencies.migrateStagedRuntimeArtifacts(script) else script
                        val migrated = migrateScript(staged, name.endsWith(".kts"), dependencyPlan)
                        if (!name.startsWith("build.")) migrated else {
                            val kotlinDsl = name.endsWith(".kts")
                            val build = if (dependencies.needsXaeroCompileView(script, blocks(script, listOf("dependencies")), kotlinDsl, dependencyPlan))
                                wireXaeroCompileView(dir, migrated, kotlinDsl)
                            else migrated
                            val nativeBuild = if (!kotlinDsl) {
                                val devRuns = scopeVanillinRuntime(build)
                                val slimArchive = retireNullRefmap(devRuns)
                                wireCatnipSides(dir, slimArchive, dependencyPlan.finalProperties["ponder_version"])
                            } else build
                            relaxMigratedCompilerWarnings(
                                wireNeoGradleRuntime(dir, Neo2612Packaging.migrate(nativeBuild, kotlinDsl), kotlinDsl)
                            )
                        }
                    }
                }
                edit(dir.resolve("gradle/modporter-testing.gradle"), Neo2612PublicRuntime::migrate)
                edit(dir.resolve("scripts/modporter_build.py"), Neo2612PublicRuntime::migrateLauncher)
                edit(dir.resolve("scripts/runtime_process_inventory.ps1"), Neo2612PublicRuntime::migrateInventory)
                edit(dir.resolve("gradle.properties")) { properties ->
                    properties.lineSequence().mapNotNull { line ->
                        val match = Regex("""^\s*([A-Za-z0-9_.]+)\s*=\s*(.*?)\s*$""").matchEntire(line) ?: return@mapNotNull line
                        val (key, value) = match.destructured
                        if (neoGradle.removedPropertyPrefixes.any { key.startsWith(it) }) return@mapNotNull null
                        when (key) {
                            "org.gradle.java.home" -> null // A source-host pin cannot select the target toolchain.
                            "minecraft_version", "minecraftVersion", "mc_version", "mcVersion" -> {
                                require(value in setOf(context.source.coordinate.minecraft, profile.coordinate.minecraft)) {
                                    "Conflicting Minecraft property $key=$value"
                                }
                                "$key=${profile.coordinate.minecraft}"
                            }
                            "neo_forge_version", "neoforge_version", "neo_version" -> "$key=${profile.loaderVersion}"
                            "minecraft_version_range" -> "$key=${profile.minecraftRange}"
                            "neoforge_version_range", "neo_version_range" -> "$key=${profile.loaderRange}"
                            "mod_version" -> "$key=${value.replace(Regex("^1\\.21\\.1(?=-)"), profile.coordinate.minecraft)}"
                            else -> dependencyPlan.propertyUpdates[key]?.let { "$key=$it" } ?: line
                        }
                    }.joinToString("\n")
                }
            }
            // Optional integrations whose dependency has no 26.1.2 build, excluded with their proof.
            dependencyPlan.sourceEdits.forEach { (file, after) ->
                val before = file.readText()
                edits[file] = after
                changes += Change(file, 1, "Exclude guarded entries into an optional integration without a 26.1.2 build", before, after,
                    Confidence.HIGH, "neo2612-optional-integrations")
            }
            dependencyPlan.deletions.forEach { file ->
                deletions.add(file)
                changes += Change(file, 1, "Remove an optional integration class whose dependency has no 26.1.2 build", file.readText(), "",
                    Confidence.HIGH, "neo2612-optional-integrations")
            }
            // Accepted 1.21.1 outputs of the skipped data generator statements move to the carried resource root, outside
            // the data generator's output directory, whose cache purges every file the 26.1.2 run does not produce.
            if (dependencyPlan.carried.isNotEmpty()) {
                val mod = GradleModLayout.modModule(root)
                val carriedRoot = mod.resolve(Neo2612CarriedOutputs.ROOT)
                for (output in dependencyPlan.carried) {
                    val target = carriedRoot.resolve(output.path)
                    require(!target.exists()) { "Carried data generator output already exists: ${root.relativize(target)}" }
                    val text = output.source.readText()
                    edits[target] = text
                    changes += Change(target, 1, "Carry the accepted 1.21.1 output of a data generator statement that needs an optional integration without a 26.1.2 build (${output.statement})",
                        "", text, Confidence.HIGH, Neo2612CarriedOutputs.RULE)
                    deletions.add(output.source)
                    changes += Change(output.source, 1, "Move the carried output out of the data generator output directory", text, "", Confidence.HIGH, Neo2612CarriedOutputs.RULE)
                }
                val script = listOf("build.gradle", "build.gradle.kts").map { mod.resolve(it) }.firstOrNull { it.isRegularFile() }
                    ?: throw IllegalArgumentException("Carried data generator outputs need the mod module's build script to add ${Neo2612CarriedOutputs.ROOT}")
                val before = edits[script] ?: script.readText()
                val after = Neo2612CarriedOutputs.wire(before, script.name.endsWith(".kts"))
                if (after != before) {
                    edits[script] = after
                    changes += Change(script, 1, "Add the carried resource root ${Neo2612CarriedOutputs.ROOT} to the main source set's resources", before, after,
                        Confidence.HIGH, Neo2612CarriedOutputs.RULE)
                }
                dependencyPlanCarried = dependencyPlan.carried
            }
            notes += dependencyPlan.notes
            // A shared Java project may also be compiled on its own as a compileOnly
            // dependency of the loader. Keep that task and the full dependency graph.
            // Only roots already admitted by the source classpath pass are eligible.
            val base = root.toAbsolutePath().normalize()
            val loader = GradleModLayout.modModule(root).toAbsolutePath().normalize()
            if (loader != base && loader.startsWith(base)) {
                val loaderName = base.relativize(loader).joinToString("/")
                for (tree in sourceJavaRoots().map { it.toAbsolutePath().normalize() }.distinct()) {
                    if (!tree.startsWith(base) || tree.startsWith(loader) || !tree.endsWith("src/main/java")) continue
                    val shared = tree.parent.parent.parent
                    if (shared == base || !shared.startsWith(base)) continue
                    listOf("build.gradle", "build.gradle.kts").forEach { scriptName ->
                        val file = root.resolve(base.relativize(shared)).resolve(scriptName)
                        edit(file) { before -> sharedModDev(before, loaderName, requireNotNull(profile.loaderVersion), scriptName.endsWith(".kts")) }
                    }
                }
            }
            // Gradle 9 build logic, exact source platform literals and Java release parameters in every build file.
            val logic = Neo2612BuildLogic(requireNotNull(profile.buildPlugin), requireNotNull(profile.buildPluginVersion))
            val buildFiles = logic.files(root)
            val releaseParameters = logic.releaseParameters(buildFiles)
            val releaseConstants = logic.releaseConstants(buildFiles)
            val javaProperty = dependencies.properties(modules)["java_version"]?.toIntOrNull()
            val versions = buildMap {
                put(context.source.coordinate.minecraft, profile.coordinate.minecraft)
                sourceLoaderVersion()?.let { put(it, requireNotNull(profile.loaderVersion)) }
            }
            buildFiles.forEach { file ->
                edit(file) { text ->
                    val kotlinFile = file.name.endsWith(".kts") || file.extension == "kt"
                    val migrated = logic.migratePlatformLiterals(logic.migrate(text, kotlinDsl = kotlinFile), versions, context.source.javaRelease to profile.javaRelease, releaseParameters, releaseConstants)
                    // Every Gradle script of the build (applied scripts and subproject scripts included) takes the target Java
                    // level; a script kept among sources (showercore's src/references copy of another project) is not built.
                    val script = file.name.endsWith(".gradle") || file.name.endsWith(".gradle.kts")
                    val relative = root.relativize(file).map { it.toString() }
                    val groovyConvention = relative.take(4) == listOf("buildSrc", "src", "main", "groovy") &&
                        file.name.endsWith(".gradle")
                    val kotlinConvention = relative.take(4) == listOf("buildSrc", "src", "main", "kotlin") &&
                        file.name.endsWith(".gradle.kts")
                    if (groovyConvention && javaProperty == context.source.javaRelease) {
                        // Precompiled Gradle conventions may choose their Java level through
                        // a common property. Change only this toolchain read, not the property
                        // shared by other loaders or unrelated code in the convention.
                        val code = SourceMask.mask(migrated)
                        if (Regex("""\b(?:def|var|val|int|String)\s+java_version\b|\bjava_version\s*=""").containsMatchIn(code)) migrated
                        else {
                            val sink = Regex("""\btoolchain\s*\.\s*languageVersion\s*=\s*JavaLanguageVersion\.of\(\s*(java_version)\s*\)""")
                            sink.findAll(code).toList().asReversed().fold(migrated) { text, match ->
                                text.replaceRange(requireNotNull(match.groups[1]).range, profile.javaRelease.toString())
                            }
                        }
                    } else if (kotlinConvention || groovyConvention || (script && "src" !in relative)) migrateJavaLevel(migrated) else migrated
                }
            }
            // Build-wide Gradle 9 rules over the migrated build logic: the shaded jar leaves out the game ModDevGradle
            // declares, and JUnit Platform tests declare the launcher Gradle 9 no longer provides.
            fun rewrite(rewrite: Neo2612BuildLogic.Rewrite, description: String, rule: String) {
                rewrite.texts.forEach { (file, after) ->
                    val before = edits[file] ?: file.readText()
                    if (before == after) return@forEach
                    edits[file] = after
                    changes += Change(file, 1, description, before, after, Confidence.HIGH, rule)
                }
                notes += rewrite.notes.map { ReportNote("Gradle 9 build logic", it) }
            }
            rewrite(logic.shadowPlatformFiles(root, buildFiles.associateWith { edits[it] ?: it.readText() }),
                "Keep ModDevGradle's game files out of ShadowJar tasks", Neo2612BuildLogic.SHADOW_PLATFORM_RULE)
            rewrite(logic.junitPlatformLauncher(root, buildFiles.associateWith { edits[it] ?: it.readText() }),
                "Declare the JUnit Platform launcher Gradle 9 no longer provides", Neo2612BuildLogic.JUNIT_LAUNCHER_RULE)
            rewrite(logic.modDevTestClasspath(root, buildFiles.associateWith { edits[it] ?: it.readText() }),
                "Attach ModDevGradle modding compile/runtime classpaths to sourceSets.test", Neo2612BuildLogic.MODDEV_TEST_CLASSPATH_RULE)
            // ModPorter's own legacy plant runtime subproject is replaced by its NeoForge 26.1.2 edition (Neo2612LegacyPlantCompat).
            val modModule = GradleModLayout.modModule(root)
            val owningBuild = listOf("build.gradle", "build.gradle.kts").map { modModule.resolve(it) }.firstOrNull { it.isRegularFile() }
            val runtime = Neo2612LegacyPlantCompat.plan(root, modModule, owningBuild?.let { it to (edits[it] ?: it.readText()) },
                requireNotNull(profile.buildPluginVersion), requireNotNull(profile.loaderVersion), profile.javaRelease)
            runtime.writes.forEach { (file, after) ->
                val before = edits[file] ?: if (file.isRegularFile()) file.readText() else ""
                if (before == after) return@forEach
                edits[file] = after
                changes += Change(file, 1, "Install the NeoForge 26.1.2 edition of ModPorter's legacy plant runtime", before, after,
                    Confidence.HIGH, Neo2612LegacyPlantCompat.RULE_ID)
            }
            notes += runtime.notes.map { ReportNote("ModPorter runtime libraries", it) }
            if (owningBuild != null) {
                val antlrModule = sourceModules().firstOrNull { module ->
                    module.key == "org.antlr:antlr4-runtime" &&
                        module.introducedBy.any { it == "net.neoforged:neoforge" }
                }
                if (antlrModule != null && usesPackage(sourceJavaRoots(), "org.antlr.v4.runtime.")) {
                    val before = edits[owningBuild] ?: owningBuild.readText()
                    val after = addTransitiveLoaderDependency(before, "org.antlr:antlr4-runtime", antlrModule.version)
                    if (after != before) {
                        edits[owningBuild] = after
                        changes += Change(
                            owningBuild, 1,
                            "Declare org.antlr:antlr4-runtime:${antlrModule.version} explicitly (no longer transitive from NeoForge 26.1.2)",
                            before, after, Confidence.HIGH, "neo2612-transitive-loader-library"
                        )
                        notes += ReportNote(
                            "Pinned dependencies",
                            "Added jarJar(implementation(\"org.antlr:antlr4-runtime:${antlrModule.version}\")) because 1.21.1 NeoForge supplied it transitively and project sources import org.antlr.v4.runtime.*"
                        )
                    }
                }
            }
            edit(root.resolve("gradle/wrapper/gradle-wrapper.properties")) { wrapper ->
                val url = Regex("""(?m)^distributionUrl=.*$""")
                require(url.containsMatchIn(wrapper)) { "Gradle wrapper distribution URL is missing" }
                var result = wrapper.replace(url, "distributionUrl=https\\://services.gradle.org/distributions/gradle-${profile.gradleVersion}-bin.zip")
                val checksum = requireNotNull(profile.gradleDistributionSha256)
                val sha = Regex("""(?m)^distributionSha256Sum=.*$""")
                result = if (sha.containsMatchIn(result)) result.replace(sha, "distributionSha256Sum=$checksum")
                    else result.trimEnd() + "\ndistributionSha256Sum=$checksum\n"
                result
            }
            edit(root.resolve("gradlew.bat")) { launcher ->
                launcher.replace(Regex("""(?m)^(set DEFAULT_JVM_OPTS=)([^\r\n]*)""")) {
                    if (it.groupValues[2].contains("--enable-native-access")) it.value
                    else it.value + " \"--enable-native-access=ALL-UNNAMED\""
                }
            }
            edit(root.resolve("gradlew")) { launcher ->
                launcher.replace(Regex("""(?m)^(DEFAULT_JVM_OPTS=)'([^\r\n]*)'$""")) {
                    if (it.groupValues[2].contains("--enable-native-access")) it.value
                    else it.groupValues[1] + "'" + it.groupValues[2] + " \"--enable-native-access=ALL-UNNAMED\"'"
                }
            }
        } catch (error: IllegalArgumentException) {
            errors += error.message ?: "Unsupported build shape"
        }
        carriedOutputs.record(root, if (errors.isEmpty()) dependencyPlanCarried else emptyList())
        if (write && errors.isEmpty()) {
            edits.forEach { (file, after) -> file.parent?.createDirectories(); file.writeText(after) }
            deletions.forEach { it.deleteIfExists() }
        }
        // Dependency decisions stay visible when only another family failed; nothing was applied then.
        val reported = if (errors.isEmpty()) notes else notes.map { ReportNote(it.section, "(not applied: this pass failed) " + it.text) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors, notes = reported)
    }

    /** Vanillin is a development renderer and embeds Flywheel, which the mod already supplies to datagen. */
    private fun scopeVanillinRuntime(script: String): String {
        val coordinate = "\"dev.engine-room.vanillin:vanillin-neoforge:\${vanillin_version}\""
        val runtime = "runtimeOnly($coordinate)"
        if (runtime !in script || "dev.engine-room.flywheel:" !in script) return script
        val code = SourceMask.mask(script)
        val declaration = Regex(Regex.escape(runtime)).findAll(script).singleOrNull { code.startsWith("runtimeOnly(", it.range.first) }
            ?: return script
        val dependenciesStart = blocks(script, listOf("dependencies")).singleOrNull { declaration.range.first in it }?.first
            ?: return script
        val data = blocks(script, listOf("neoForge", "runs", "data")).singleOrNull() ?: return script
        if (!Regex("""\bclientData\s*\(""").containsMatchIn(code.substring(data))) return script
        val configuration = """
            def modporterVanillinRuntime = configurations.create("modporterVanillinRuntime") {
                canBeResolved = false
                canBeConsumed = false
            }
            neoForge.runs.configureEach {
                if (name != "data") {
                    additionalRuntimeClasspathConfiguration.extendsFrom(modporterVanillinRuntime)
                }
            }
        """.trimIndent()
        val newline = if ("\r\n" in script) "\r\n" else "\n"
        return script.replaceRange(declaration.range, "add(modporterVanillinRuntime.name, $coordinate)")
            .replaceRange(dependenciesStart, dependenciesStart, configuration.replace("\n", newline) + newline + newline)
    }

    /** A build without a refmap producer cannot pass an unassigned refmap Provider into its slim archive. */
    private fun retireNullRefmap(script: String): String {
        if ("from(refmap)" !in script) return script
        val code = SourceMask.mask(script)
        val declaration = Regex("""(?m)^Provider<RegularFile> refmap[ \t]*\r?\n""").findAll(code).singleOrNull() ?: return script
        val archiveInput = Regex("""(?m)^[ \t]+from\(refmap\)[ \t]*\r?\n""").findAll(code).singleOrNull() ?: return script
        require(declaration.range.last < archiveInput.range.first && Regex("""\brefmap\b""").findAll(code).count() == 2) {
            "Legacy refmap is assigned or used outside the slim archive; its producer needs an explicit migration"
        }
        return script.removeRange(archiveInput.range).removeRange(declaration.range)
    }

    /** Ponder 26.1.2 declares Catnip as a required mod. ModDev's Jar-in-Jar does not package its Gradle transitives. */
    private fun bundleCatnipWithSides(script: String, ponderVersion: String?): String {
        val ponder = "jarJar(implementation(\"${Neo2612LibraryApiSurfaces.PONDER_MODULE}:\${ponder_version}\"))"
        if (ponder !in script) return script
        require("${Neo2612LibraryApiSurfaces.PONDER_MODULE}:$ponderVersion" == Neo2612LibraryApiSurfaces.TARGET_PONDER) {
            "The pinned Catnip bundle needs the audited target Ponder version"
        }
        val coordinate = Neo2612LibraryApiSurfaces.TARGET_CATNIP
        require(dependencies.selectsUpstream(coordinate.substringBeforeLast(':'), coordinate)) {
            "The pinned Catnip bundle needs Ponder's audited Catnip version"
        }
        val code = SourceMask.mask(script)
        val line = Regex("(?m)^([ \\t]*)${Regex.escape(ponder)}[ \\t]*(?=\\r?$)").findAll(script)
            .single { code.startsWith("jarJar(implementation(", it.range.first + it.groupValues[1].length) }
        val dependenciesStart = blocks(script, listOf("dependencies")).single { line.range.first in it }.first
        val replacement = """
            jarJar(implementation(project.modporterCatnip))
            jarJar(implementation("${Neo2612LibraryApiSurfaces.PONDER_MODULE}:${'$'}{ponder_version}") {
                exclude group: "net.createmod.catnip", module: "catnip-neoforge"
            })
        """.trimIndent()
        val newline = if ("\r\n" in script) "\r\n" else "\n"
        val scoped = replacement.lineSequence().joinToString(newline) { line.groupValues[1] + it }
        return script.replaceRange(line.range, scoped).replaceRange(dependenciesStart, dependenciesStart,
            "apply from: file('$CATNIP_SCRIPT')" + newline + newline)
    }

    private fun catnipSideScript(): String {
        fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
            .bufferedReader().use { it.readText() }
        val coordinate = Neo2612LibraryApiSurfaces.TARGET_CATNIP
        val evidence = Json.parseToJsonElement(resource("ponder-catnip-type-relocations.json")).jsonObject
        val hash = evidence.getValue("targetModules").jsonObject.getValue(coordinate.substringBeforeLast(':')).jsonPrimitive.content
        val version = coordinate.substringAfterLast(':')
        require(hash.matches(Regex("[0-9a-f]{64}")) && evidence.getValue("targetVersion").jsonPrimitive.content == version)
        return resource("catnip-sides.gradle.template").replace("@CATNIP_COORDINATE@", coordinate)
            .replace("@CATNIP_VERSION@", version).replace("@CATNIP_SHA256@", hash)
    }

    private fun usesPackage(javaRoots: List<Path>, packagePrefix: String): Boolean =
        javaRoots.filter { it.isDirectory() }.any { root ->
            java.nio.file.Files.walk(root).use { files ->
                files.anyMatch { file ->
                    file.isRegularFile() && file.extension == "java" && file.readText().contains(packagePrefix)
                }
            }
        }

    internal fun addTransitiveLoaderDependency(script: String, moduleKey: String, version: String): String {
        if (moduleKey in script) return script
        val depBlock = blocks(script, listOf("dependencies")).firstOrNull() ?: return script
        val close = depBlock.last
        val newline = if ("\r\n" in script) "\r\n" else "\n"
        val insertion = "    jarJar(implementation(\"$moduleKey:$version\"))$newline"
        val prefix = if (close > 0 && script[close - 1] != '\n') newline else ""
        return script.replaceRange(close, close, "$prefix$insertion")
    }

    private companion object {
        const val CATNIP_SCRIPT = "gradle/modporter-catnip-sides.gradle"
        private val BENCHMARK_SYSTEM_PROPERTY = Regex(
            """(?m)^[ \t]*systemProperty(?:\s+['"]|\(['"])(?:modporter\.benchmark\.|modporter\.strictSpawn\.|modporter\.strictStation\.|modporter\.clientWorldValidation\.|modporter\.capabilityProbe\.)[^'"\r\n]+['"][^\r\n]*(?:\r?\n|$)"""
        )
    }

    /** Gradle properties this build profile rewrites, with their target values (null: removed). */
    private fun managedProperties(modules: List<Path>): Map<String, String?> {
        val profile = context.target
        val source = dependencies.properties(modules)
        val managed = linkedMapOf<String, String?>("org.gradle.java.home" to null)
        listOf("minecraft_version", "minecraftVersion", "mc_version", "mcVersion").forEach { managed[it] = profile.coordinate.minecraft }
        listOf("neo_forge_version", "neoforge_version", "neo_version").forEach { managed[it] = profile.loaderVersion }
        managed["minecraft_version_range"] = profile.minecraftRange
        listOf("neoforge_version_range", "neo_version_range").forEach { managed[it] = profile.loaderRange }
        source["mod_version"]?.let { managed["mod_version"] = it.replace(Regex("^1\\.21\\.1(?=-)"), profile.coordinate.minecraft) }
        source.keys.filter { key -> neoGradle.removedPropertyPrefixes.any { key.startsWith(it) } }.forEach { managed[it] = null }
        return managed
    }

    private fun migrateScript(source: String, kotlinDsl: Boolean, dependencyPlan: Neo2612Dependencies.Plan): String {
        var result = source
        fun replaceActive(pattern: Regex, replacement: (MatchResult) -> String) {
            val active = SourceMask.mask(result)
            for (match in pattern.findAll(active).toList().asReversed()) {
                result = result.replaceRange(match.range, replacement(match))
            }
        }
        fun plugin(id: String, version: String) {
            val pattern = Regex("""\bid\s*(?:\(\s*)?(['"])${Regex.escape(id)}\1\s*\)?\s*version\s*(?:\(\s*)?(['"])([^'"]+)\2(?:\s*\))?""")
            val active = SourceMask.mask(result, literals = false)
            val identifiers = SourceMask.mask(result)
            pattern.findAll(active).filter { identifiers.substring(it.range.first, it.range.first + 2) == "id" }
                .toList().asReversed().forEach { match ->
                result = result.replaceRange(requireNotNull(match.groups[3]).range, version)
            }
        }
        plugin(requireNotNull(context.target.buildPlugin), requireNotNull(context.target.buildPluginVersion))
        plugin(neoGradle.plugin, neoGradle.version)
        plugin("org.gradle.toolchains.foojay-resolver-convention", "1.0.0")
        // A NeoGradle build names its runs at the top level; on 26.1 a run named `data` is a `clientData` run.
        if (usesNeoGradle(result)) neoGradle.runRenames.forEach { (from, to) ->
            blocks(result, listOf("runs", from)).filter { result.startsWith(from, it.first) }.asReversed().forEach { range ->
                result = result.replaceRange(range.first, range.first + from.length, to)
            }
        }
        result = migrateJavaLevel(result)
        val activeForProps = SourceMask.mask(result, literals = false)
        for (match in BENCHMARK_SYSTEM_PROPERTY.findAll(activeForProps).toList().asReversed()) {
            result = result.removeRange(match.range)
        }
        replaceActive(Regex("""(?m)^(\s*(?:project\.)?)archivesBaseName(\s*=)""")) { "${it.groupValues[1]}base.archivesName${it.groupValues[2]}" }
        replaceActive(Regex("""\barchivesBaseName\b""")) { "base.archivesName.get()" }
        // Remove only the named configuration block. Strings/comments do not contribute braces.
        blocks(result, listOf("neoForge", "parchment")).asReversed().forEach { range ->
            result = result.removeRange(range)
        }
        val withoutLiterals = SourceMask.mask(result)
        val dataRuns = blocks(result, listOf("neoForge", "runs", "data"))
        Regex("""\bdata\s*\(\s*\)""").findAll(withoutLiterals).filter { match ->
            dataRuns.any { match.range.first in it }
        }.toList().asReversed().forEach {
            result = result.replaceRange(it.range, "clientData()")
        }
        if (!kotlinDsl) result = qualifyBareDataRun(result, dependencyPlan.finalProperties["mod_id"])
        if (!kotlinDsl && result.contains("modporter_gametest_dimensions")) {
            val newline = if ("\r\n" in result) "\r\n" else "\n"
            val dataMajor = requireNotNull(context.target.dataPackFormat)
            val dataMinor = context.target.dataPackMinor ?: 0
            result = Regex("""(['"])run/world/datapacks/modporter_gametest_dimensions\1""")
                .replace(result) { "${it.groupValues[1]}run/gametest-packs/modporter_gametest_dimensions${it.groupValues[1]}" }
            result = Regex("""(?m)\bpack_format\s*:\s*48\b""")
                .replace(result, "min_format: [$dataMajor, $dataMinor], max_format: [$dataMajor, $dataMinor]")
            for (range in blocks(result, listOf("neoForge", "runs", "gameTestServer")).asReversed()) {
                val blockText = result.substring(range)
                if ("--packs" in blockText) continue
                val closeIndex = range.last
                val lineStart = result.lastIndexOf('\n', closeIndex).let { if (it < 0) 0 else it + 1 }
                val closingIndent = result.substring(lineStart, closeIndex).takeWhile { it == ' ' || it == '\t' }
                val insertion = "${closingIndent}    programArguments.addAll '--packs', file('run/gametest-packs').absolutePath$newline"
                result = result.replaceRange(lineStart, lineStart, insertion)
            }
        }
        return dependencies.migrate(result, blocks(result, listOf("dependencies")), kotlinDsl, dependencyPlan)
    }

    // Empty --mod makes the 26.1 client generator shut down the shared executor
    // before NeoForge starts its lookup. Only supply arguments for a bare run
    // and a single, property-backed mod declaration. Keep explicit runs intact.
    private fun qualifyBareDataRun(script: String, modId: String?): String {
        if (modId == null || !modId.matches(Regex("[a-z][a-z0-9_]{1,63}"))) return script
        val runs = blocks(script, listOf("neoForge", "runs", "data")).singleOrNull() ?: return script
        val mods = blocks(script, listOf("neoForge", "mods")).singleOrNull() ?: return script
        val active = SourceMask.mask(script, literals = false)
        if (!Regex("""mods\s*\{\s*"\$\{mod_id}"\s*\{\s*sourceSet\s+sourceSets\.main\s*;?\s*}\s*}""")
                .matches(active.substring(mods))) return script
        val masked = SourceMask.mask(script)
        if (Regex("""\b(?:programArguments?|args)\b""").containsMatchIn(masked)) return script
        val body = active.substring(runs)
        if (!Regex("""data\s*\{\s*clientData\s*\(\s*\)\s*;?\s*}""").matches(body)) return script
        val end = masked.indexOf(')', runs.first + body.indexOf("clientData")) + 1
        val args = "; programArguments.addAll '--mod', mod_id, '--all', '--output', file('src/generated/resources').absolutePath"
        return script.replaceRange(end, end, args)
    }

    private fun usesNeoGradle(script: String): Boolean {
        val active = SourceMask.mask(script)
        return Regex("""\bid\s*\(?\s*(['"])${Regex.escape(neoGradle.plugin)}\1""")
            .findAll(SourceMask.mask(script, literals = false)).any { active.startsWith("id", it.range.first) }
    }

    private fun neoGradleRuntimeScript(): String {
        val copy = neoGradle.runtimeDuplicate
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/neogradle-runtime.gradle.template"))
            .bufferedReader().use { it.readText() }.replace("@PLUGIN@", neoGradle.plugin).replace("@FILE@", copy.file)
            .replace("@CONTAINER@", copy.container).replace("@ENTRY@", copy.entry).replace("@SHA256@", copy.sha256)
    }

    /**
     * The source Java level a build script sets for the game's compile and its configurations' JVM attribute: the toolchain
     * (`JavaLanguageVersion.of(n)`), `JavaVersion.VERSION_n` and the JavaCompile release. Every Gradle script of the build gets
     * it, not only the root and mod module scripts: a script they apply (e.g., `gradle/java.gradle`, `apply(from:
     * "./gradle/java.gradle")`, sets `java.toolchain.languageVersion = JavaLanguageVersion.of(21)` and `it.options.release = 21`)
     * otherwise leaves the project at Java 21, whose runtimeClasspath then asks for libraries compatible with JVM 21 and
     * cannot take 26.1.2 libraries published for Java 25 (Ponder, catnip, Flywheel, NeoForge itself).
     */
    private fun migrateJavaLevel(source: String): String {
        var result = source
        fun replaceActive(pattern: Regex, replacement: (MatchResult) -> String) {
            val active = SourceMask.mask(result)
            for (match in pattern.findAll(active).toList().asReversed()) result = result.replaceRange(match.range, replacement(match))
        }
        replaceActive(Regex("""JavaLanguageVersion\.of\(\s*(?:17|21|25)\s*\)""")) { "JavaLanguageVersion.of(${context.target.javaRelease})" }
        replaceActive(Regex("""\bJavaVersion\.VERSION_(?:17|21)\b""")) { "JavaVersion.VERSION_${context.target.javaRelease}" }
        return migrateCompilerRelease(result)
    }

    private fun migrateCompilerRelease(source: String): String {
        val code = SourceMask.mask(source)
        val type = "(?:org\\.gradle\\.api\\.tasks\\.compile\\.)?JavaCompile"
        val declaration = Regex("\\btasks\\.withType\\s*(?:\\(\\s*$type(?:\\.class|::class\\.java)?\\s*\\)|<\\s*$type\\s*>\\s*\\(\\s*\\))\\s*(?:\\.(?:configureEach|all)\\s*)?\\{")
        val scopes = declaration.findAll(code).map { match ->
            var depth = 1
            var end = match.range.last + 1
            while (end < code.length && depth > 0) when (code[end++]) { '{' -> depth++; '}' -> depth-- }
            require(depth == 0) { "Unclosed JavaCompile configuration block" }
            require(!Regex("""\b(?:def|val|var)\s+options\b""").containsMatchIn(code.substring(match.range.last + 1, end))) {
                "JavaCompile options are shadowed by a local value"
            }
            match.range.last until end
        }.toList()
        var result = source
        // `options` or the block's implicit `it` parameter (`tasks.withType(JavaCompile).configureEach { it.options.release = 21 }`).
        val forms = listOf(Regex("""(?m)^[ \t]*(?:it\.)?options\.release\s*=\s*(17|21)\b"""), Regex("""(?m)^[ \t]*(?:it\.)?options\.release\.set\(\s*(17|21)\s*\)"""))
        for (form in forms) for (match in form.findAll(code).toList().asReversed()) {
            if (scopes.none { match.range.first in it }) continue
            result = result.replaceRange(requireNotNull(match.groups[1]).range, context.target.javaRelease.toString())
        }
        return result
    }

    internal fun relaxMigratedCompilerWarnings(script: String): String {
        if ("-Werror" !in script) return script
        var result = script
        result = result.replace(Regex("""(?m)^[ \t]*(?:[A-Za-z0-9_.]+\.)?compilerArgs\s*<<\s*["']-Werror["']\s*;?\r?\n?"""), "")
        result = result.replace(Regex("""(?m)^[^\r\n]*compilerArgs\s*\.\s*add\(\s*["']-Werror["']\s*\)\s*;?\r?\n?"""), "")
        result = result.replace(Regex("""\s*<<\s*["']-Werror["']"""), "")
        result = result.replace(Regex("""["']-Werror["']\s*,\s*"""), "")
        result = result.replace(Regex("""\s*,\s*["']-Werror["']"""), "")
        return result
    }

    internal fun sharedModDev(source: String, loader: String, target: String, kotlinDsl: Boolean = false): String {
        val marker = "// modporter-shared-compile-inputs-v1"
        if (marker in source) return source
        val plugins = SourceMask.mask(source, literals = false)
        if (!Regex("""\bid\s*\(?\s*["']net\.neoforged\.moddev["']""").containsMatchIn(plugins)) return source
        val config = blocks(source, listOf("neoForge")).singleOrNull() ?: return source
        val masked = SourceMask.mask(source)
        val assignment = Regex("""(?m)^[ \t]*neoFormVersion\s*=\s*[\w.]+[ \t]*;?[ \t]*$""")
            .findAll(masked).singleOrNull { it.range.first in config } ?: return source
        require(loader.matches(Regex("""[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*"""))) { "Unsupported loader module path: $loader" }
        val line = source.substring(assignment.range)
        val versionLine = if (kotlinDsl) "version = \"$target\"" else "version = '$target'"
        var migrated = source.replaceRange(assignment.range, line.takeWhile { it.isWhitespace() } + versionLine)
        for (part in blocks(migrated, listOf("neoForge", "parchment")).asReversed()) {
            migrated = migrated.removeRange(part)
        }
        // Keep sourceSets untouched: consumers may expose the one original source
        // directory as an outgoing variant. Only javac needs the generated helpers.
        val block = if (kotlinDsl) """
            $marker
            tasks.named<org.gradle.api.tasks.compile.JavaCompile>("compileJava") {
                source(rootProject.fileTree("$loader/src/main/java") {
                    include("com/modporter/generated/**/*.java")
                    exclude("com/modporter/generated/**/loader/**/*.java")
                })
            }
        """.trimIndent() else """
            $marker
            tasks.named('compileJava', org.gradle.api.tasks.compile.JavaCompile) {
                source(rootProject.fileTree('$loader/src/main/java') {
                    include 'com/modporter/generated/**/*.java'
                    exclude 'com/modporter/generated/**/loader/**/*.java'
                })
            }
        """.trimIndent()
        return migrated.trimEnd() + "\n\n" + block + "\n"
    }

    private fun blocks(source: String, path: List<String>): List<IntRange> {
        val active = SourceMask.mask(source)
        var parents = listOf(0 until source.length)
        for (name in path) {
            parents = parents.flatMap { parent ->
                Regex("\\b${Regex.escape(name)}\\s*\\{").findAll(active, parent.first)
                    .takeWhile { it.range.last <= parent.last }.map { match ->
                        var depth = 1
                        var end = match.range.last + 1
                        while (end <= parent.last && depth > 0) {
                            when (active[end++]) { '{' -> depth++; '}' -> depth-- }
                        }
                        require(depth == 0) { "Unclosed $name block" }
                        match.range.first until end
                    }.toList()
            }
        }
        return parents
    }
}

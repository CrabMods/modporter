package com.modporter.platforms.neoforge

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.*
import com.modporter.platforms.PlatformProfile
import kotlinx.serialization.json.*
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

/** Additional complete Java source trees consumed by this exact Gradle compile task.
 * Only accept conventional sources inside the copied build. A filtered subset must
 * never cause the whole sibling module to be rewritten. */
internal fun sharedCompileRoots(project: Path, module: Path, declared: List<Path>, compiled: List<Path>): List<Path> {
    val root = project.toAbsolutePath().normalize()
    val leaf = module.toAbsolutePath().normalize()
    val sources = compiled.map { it.toAbsolutePath().normalize() }.toSet()
    val candidates = linkedSetOf<Path>()
    for (file in sources) {
        if (file.extension != "java" || declared.any { file.startsWith(it) && it.startsWith(leaf) }) continue
        val tree = generateSequence(file.parent) { it.parent }.firstOrNull { it.endsWith("src/main/java") } ?: continue
        require(tree.startsWith(root) && tree.toRealPath().startsWith(root.toRealPath()) &&
            tree.toRealPath() == root.toRealPath().resolve(root.relativize(tree)) &&
            root.relativize(tree).none { it.toString() in setOf("build", ".gradle", "buildSrc", ".modporter") }) {
            "Shared compile source is outside the migrated build: $file"
        }
        require(file.isRegularFile(NOFOLLOW_LINKS) && file.toRealPath() == tree.toRealPath().resolve(tree.relativize(file))) {
            "Invalid shared Java source: $file"
        }
        candidates.add(tree)
    }
    for (tree in candidates) {
        val actual = Files.walk(tree).use { files ->
            files.filter { it.extension == "java" && it.isRegularFile(NOFOLLOW_LINKS) }.toList().toSet()
        }
        require(actual.isNotEmpty() && actual == sources.filter { it.startsWith(tree) }.toSet()) {
            "Partial shared source selection cannot be migrated as a whole tree: $tree"
        }
    }
    return candidates.sorted()
}

/** Only migrate complete, actually packaged resource trees beside admitted Java sources. */
internal fun sharedResourceRoots(project: Path, sharedJava: List<Path>, packaged: List<Path>): List<Path> {
    val build = project.toAbsolutePath().normalize()
    val sources = packaged.map { it.toAbsolutePath().normalize() }.toSet()
    return sharedJava.map { it.toAbsolutePath().normalize().resolveSibling("resources") }.distinct().filter { tree ->
        val selected = sources.filter { it.startsWith(tree) }.toSet()
        if (selected.isEmpty()) return@filter false
        require(tree.startsWith(build) && tree.endsWith("src/main/resources") &&
            tree.toRealPath() == build.toRealPath().resolve(build.relativize(tree))) {
            "Shared resource tree is outside the migrated build: $tree"
        }
        val actual = Files.walk(tree).use { files ->
            files.peek { path ->
                require(!path.isSymbolicLink() && path.toRealPath() == build.toRealPath().resolve(build.relativize(path))) {
                    "Invalid shared resource: $path"
                }
            }.filter { it.isRegularFile(NOFOLLOW_LINKS) }.toList().toSet()
        }
        require(actual == selected) { "Partial shared resources cannot be migrated as a whole tree: $tree" }
        true
    }.sorted()
}

/** Resolve the real source classpath before its Gradle profile is migrated. */
class NeoForgeSourceClasspath(
    private val profile: PlatformProfile,
    private val offline: Boolean,
    private val resolveMissingJar: (Path, Path) -> ResolvedMissingJar? = { _, _ -> null },
    private val required: (Path) -> Boolean
) : ProjectScopedPass {
    override val name = "${profile.platform} source classpath"
    override val order = -2
    override val migratesBuildRoot = true
    var solver: CombinedTypeSolver? = null
        private set
    var receipt: Path? = null
        private set
    /** The resolved source compile classpath JARs (staged copies for project-owned outputs). */
    var artifacts: List<Path> = emptyList()
        private set
    /** The NeoForge version the source build resolved (for example 21.1.230). */
    var loaderVersion: String? = null
        private set
    /** Declared Java source roots bound by [solver]: main first, then every other source set with Java sources. */
    var javaRoots: List<Path> = emptyList()
        private set
    /** Main Java source roots (module main + shared common main roots) compiled into the primary artifact. */
    var mainJavaRoots: Set<Path> = emptySet()
        private set
    var sharedResources: List<Path> = emptyList()
        private set
    /** Module identities of the resolved 1.21.1 compile and runtime artifacts of every source set. */
    var modules: List<ResolvedSourceModule> = emptyList()
        private set
    /** The watchdog record of the last resolution run (modporter.resolution-watchdog.v1): durations, limits and outcome. */
    var resolution: JsonObject? = null
        private set
    override fun finishProject(projectDir: Path) {
        solver = null; artifacts = emptyList(); javaRoots = emptyList(); mainJavaRoots = emptySet(); sharedResources = emptyList()
        modules = emptyList(); resolution = null
    }
    override fun analyze(projectDir: Path) = PassResult(name, emptyList(), errors = if (required(GradleModLayout.modModule(projectDir))) listOf(
        "Typed API analysis needs a source classpath receipt produced in an output project; use port to prepare it without changing the original input") else emptyList())
    override fun apply(projectDir: Path): PassResult {
        return try {
            if (!required(GradleModLayout.modModule(projectDir))) return PassResult(name, emptyList())
            val javaHome = findJava(profile.javaRelease)
            val stage = projectDir.resolve(".modporter/source-sdk")
            // A project-owned launcher can reject untracked files in its Git worktree before Gradle runs.
            // Keep the init script, manifest and redirected log outside that tree until the launcher succeeds.
            val scratch = resolutionScratch(projectDir)
            val init = scratch.resolve("resolve.init.gradle")
            init.writeBytes(requireNotNull(javaClass.getResourceAsStream("/platforms/neoforge/source-classpath.init.gradle")).use { it.readBytes() })
            val manifest = scratch.resolve("classpath-current.json")
            val leaf = GradleModLayout.modModule(projectDir)
            val taskPrefix = projectDir.toAbsolutePath().normalize().relativize(leaf.toAbsolutePath().normalize())
                .joinToString(":").takeIf { it.isNotEmpty() }?.let { ":$it:" } ?: ":" // a root task path, never an unqualified name every subproject answers
            val arguments = mutableListOf("--init-script", init.toAbsolutePath().toString(), "${taskPrefix}modporterSourceClasspath",
                "-Dmodporter.sourceClasspathOutput=${manifest.toAbsolutePath()}", "-Dorg.gradle.java.home=$javaHome",
                "--console=plain", "--no-daemon", "--no-configuration-cache", "--no-build-cache")
            if (offline) arguments += "--offline"
            val log = Files.createFile(scratch.resolve("resolve-current.log"))
            val builder = neoForgeGradleProcess(projectDir, arguments, javaHome)
                .redirectErrorStream(true).redirectOutput(log.toFile())
            val process = try {
                builder.start()
            } catch (failure: IOException) {
                throw IllegalStateException("Source classpath launcher could not start; see $log", failure)
            }
            // Lead decision 4: stopped only after 600 s without new output, or after the overall cap; durations are recorded.
            val watchdog = ResolutionWatchdog()
            val waited = watchdog.await({ millis -> process.waitFor(millis, TimeUnit.MILLISECONDS) }, { log.toFile().length() })
            resolution = waited.record(watchdog.stallMillis, watchdog.capMillis)
            val watchdogRecord = scratch.resolve("resolve-watchdog-current.json")
            watchdogRecord.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), resolution!!) + "\n")
            if (!waited.exited) {
                process.descendants().forEach { it.destroy() }
                process.destroy()
                error("Source classpath resolution ${waited.failure} after ${waited.elapsedMillis / 1000} s; see $log")
            }
            require(process.exitValue() == 0 && Files.isRegularFile(manifest, NOFOLLOW_LINKS)) {
                "Source classpath resolution failed (exit ${process.exitValue()}); see $log"
            }
            val document = Json.parseToJsonElement(manifest.readText()).jsonObject
            val loaderVersion = document.getValue("loaderVersion").jsonPrimitive.content
            this.loaderVersion = loaderVersion
            val game = profile.coordinate.minecraft
            val loaderPrefix = if (game.startsWith("1.")) game.removePrefix("1.") + "." else game + "."
            require(loaderVersion.startsWith(loaderPrefix)) { "Resolved NeoForge $loaderVersion does not match ${profile.platform}" }
            try {
                for (directory in listOf(stage.parent, stage)) {
                    if (!Files.exists(directory, NOFOLLOW_LINKS)) Files.createDirectory(directory)
                    require(Files.isDirectory(directory, NOFOLLOW_LINKS)) { "Source classpath evidence directory is not local: $directory; see $log" }
                }
                for (file in listOf(init, manifest, log, watchdogRecord)) {
                    Files.copy(file, stage.resolve(file.fileName), REPLACE_EXISTING)
                }
                val binding = stage.resolve("processed-mod.json")
                val metadata = document["processedMod"] as? JsonObject
                if (metadata != null) {
                    require(Path.of(metadata.getValue("module").jsonPrimitive.content).toAbsolutePath().normalize() ==
                        leaf.toAbsolutePath().normalize()) { "Processed mod descriptor belongs to another module" }
                    metadata.toString().byteInputStream().use { Files.copy(it, binding, REPLACE_EXISTING) }
                } else if (Files.exists(binding, NOFOLLOW_LINKS)) {
                    require(Files.isRegularFile(binding, NOFOLLOW_LINKS)) { "Unexpected processed mod evidence path" }
                    Files.delete(binding)
                }
            } catch (failure: IOException) {
                throw IllegalStateException("Source classpath evidence could not be archived; see $log", failure)
            }
            // Keep a failed attempt's external diagnostics, but remove only this invocation's files after archival.
            for (file in listOf(init, manifest, log, watchdogRecord, scratch)) runCatching { Files.deleteIfExists(file) }
            val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.valueOf("JAVA_${profile.javaRelease}"))
            val types = CombinedTypeSolver()
            configuration.setSymbolResolver(JavaSymbolSolver(types))
            val declared = document.getValue("sourceRoots").jsonArray.map { Path.of(it.jsonPrimitive.content).toAbsolutePath().normalize() }
            val shared = sharedCompileRoots(projectDir, leaf, declared,
                document["mainCompileSources"]?.jsonArray.orEmpty().map { Path.of(it.jsonPrimitive.content) })
            val mainRoots = (declared + shared).distinct()
            val packaged = sharedResourceRoots(projectDir, shared,
                document["mainResourceSources"]?.jsonArray.orEmpty().map { Path.of(it.jsonPrimitive.content) })
            mainRoots.filter { it.isDirectory() }.forEach { types.add(JavaParserTypeSolver(it, configuration)) }
            val fingerprints = mutableListOf<JsonObject>()
            val jars = mutableListOf<Path>()
            val substitutedModules = mutableListOf<ResolvedSourceModule>()
            for (element in document.getValue("classpath").jsonArray) {
                val declaredPath = Path.of(element.jsonPrimitive.content).toAbsolutePath().normalize()
                val substituted = if (!declaredPath.exists() && declaredPath.extension.equals("jar", ignoreCase = true)) {
                    resolveMissingJar(leaf, declaredPath)
                } else null
                val original = substituted?.file ?: declaredPath
                require(original.exists()) { "Resolved classpath member is missing: $declaredPath" }
                substituted?.sourceModule?.let { substitutedModules += it }
                if (original.isDirectory()) {
                    // A sibling module of this build (worldedit-core for worldedit-neoforge) contributes its
                    // compiled classes directory: the project's own build output, packed into a staged JAR.
                    require(original.startsWith(projectDir.toAbsolutePath().normalize())) {
                        "Source classpath directory needs a compiled-artifact adapter: $original"
                    }
                    val packed = packDirectory(original, stage.resolve("artifacts"))
                    types.add(JarTypeSolver(packed))
                    jars.add(packed) // a Path is also an Iterable<Path>: add it whole
                    fingerprints += buildJsonObject { put("path", packed.toString()); put("sha256", sha256(packed)); put("packedFrom", original.toString()) }
                    continue
                }
                require(original.isRegularFile()) { "Source classpath directory needs a compiled-artifact adapter: $original" }
                val hash = sha256(original)
                if (original.extension != "jar") {
                    // A non-JAR archive (ModDevGradle 1.0's NeoForm config zip) is on javac's classpath too;
                    // it contributes types only if it holds class files, which this inspection proves.
                    val classes = runCatching { java.util.zip.ZipFile(original.toFile()).use { zip -> zip.entries().asSequence().count { it.name.endsWith(".class") } } }
                        .getOrElse { throw IllegalArgumentException("Source classpath member is not a readable archive: $original") }
                    require(classes == 0) { "Source classpath archive holds classes but is not a JAR: $original" }
                    fingerprints += buildJsonObject { put("path", original.toString()); put("sha256", hash); put("classFiles", 0) }
                    continue
                }
                // Any output of this build (the root's or a subproject's build directory) is staged: the solver keeps
                // its JAR open for the whole port, and on Windows the migrated build could then not rewrite it.
                val owned = if (buildOutput(projectDir, original)) {
                    val copy = stage.resolve("artifacts/$hash.jar")
                    copy.parent.createDirectories()
                    if (!copy.exists()) Files.copy(original, copy)
                    require(sha256(copy) == hash)
                    copy
                } else original
                types.add(JarTypeSolver(owned))
                jars.add(owned)
                fingerprints += buildJsonObject { put("path", owned.toString()); put("sha256", hash) }
            }
            // Other declared source sets (test sources, separate test mods) share one solver with main; their
            // classpath adds library types only, and source-set outputs are bound through their source roots.
            val extraRoots = mutableListOf<Path>()
            val extraFingerprints = mutableListOf<JsonObject>()
            val boundJars = jars.map { it.toAbsolutePath().normalize() }.toMutableSet()
            for (set in document["sourceSets"]?.jsonArray.orEmpty().map { it.jsonObject }) {
                val setName = set.getValue("name").jsonPrimitive.content
                val roots = set.getValue("sourceRoots").jsonArray.map { Path.of(it.jsonPrimitive.content).toAbsolutePath().normalize() }
                    .filter { it.isDirectory() && it !in mainRoots && it !in extraRoots }
                if (roots.none { root -> Files.walk(root).use { files -> files.anyMatch { it.isRegularFile() && it.extension == "java" } } }) continue
                roots.forEach { types.add(JavaParserTypeSolver(it, configuration)); extraRoots.add(it) }
                for (element in set.getValue("classpath").jsonArray) {
                    val declaredPath = Path.of(element.jsonPrimitive.content).toAbsolutePath().normalize()
                    val substituted = if (!declaredPath.exists() && declaredPath.extension.equals("jar", ignoreCase = true)) {
                        resolveMissingJar(leaf, declaredPath)
                    } else null
                    val original = substituted?.file ?: declaredPath
                    require(original.exists()) { "Source set '$setName' classpath member is missing: $declaredPath" }
                    substituted?.sourceModule?.let { substitutedModules += it }
                    if (original in boundJars) continue
                    val member = if (original.isDirectory()) {
                        require(original.startsWith(projectDir.toAbsolutePath().normalize())) {
                            "Source set '$setName' classpath directory needs a compiled-artifact adapter: $original"
                        }
                        packDirectory(original, stage.resolve("artifacts"))
                    } else {
                        require(original.extension == "jar") { "Source set '$setName' classpath member is not a JAR: $original" }
                        if (buildOutput(projectDir, original)) {
                            val hash = sha256(original)
                            stage.resolve("artifacts/$hash.jar").also { copy ->
                                copy.parent.createDirectories()
                                if (!copy.exists()) Files.copy(original, copy)
                                require(sha256(copy) == hash)
                            }
                        } else original
                    }
                    types.add(JarTypeSolver(member))
                    boundJars.add(original)
                    extraFingerprints += buildJsonObject { put("sourceSet", setName); put("path", member.toString()); put("sha256", sha256(member)) }
                }
            }
            types.add(ReflectionTypeSolver())
            types.add(ClassLoaderTypeSolver(ClassLoader.getPlatformClassLoader()))
            val bound = stage.resolve("inventory-current.json")
            bound.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), buildJsonObject {
                put("schema", "modporter.source-classpath.v1")
                put("platform", profile.platform)
                put("javaRelease", profile.javaRelease)
                put("loaderVersion", document.getValue("loaderVersion"))
                put("javaHome", javaHome.toString())
                val javaRoot = leaf.resolve("src/main/java")
                put("sourceFiles", JsonArray(if (javaRoot.isDirectory()) Files.walk(javaRoot).use { paths ->
                    paths.filter { it.isRegularFile() && it.extension == "java" }.sorted().map { source -> buildJsonObject {
                        put("path", leaf.relativize(source).toString().replace('\\', '/')); put("sha256", sha256(source))
                    } }.toList()
                } else emptyList()))
                if (shared.isNotEmpty()) {
                    val build = projectDir.toAbsolutePath().normalize()
                    put("sharedCompileSources", JsonArray(shared.flatMap { root ->
                        Files.walk(root).use { files ->
                            files.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "java" }.sorted().map { file ->
                                buildJsonObject {
                                    put("path", build.relativize(file).toString().replace('\\', '/'))
                                    put("sha256", sha256(file))
                                }
                            }.toList()
                        }
                    }))
                }
                if (packaged.isNotEmpty()) {
                    val build = projectDir.toAbsolutePath().normalize()
                    put("sharedResourceSources", JsonArray(packaged.flatMap { tree ->
                        Files.walk(tree).use { paths ->
                            paths.filter { it.isRegularFile(NOFOLLOW_LINKS) }.sorted().map { source -> buildJsonObject {
                                put("path", build.relativize(source).toString().replace('\\', '/'))
                                put("sha256", sha256(source))
                            } }.toList()
                        }
                    }))
                }
                put("module", document.getValue("project"))
                resolution?.let { put("resolution", it) }
                put("artifacts", JsonArray(fingerprints))
                if (extraRoots.isNotEmpty()) {
                    put("sourceSetFiles", JsonArray(extraRoots.flatMap { root -> Files.walk(root).use { paths ->
                        paths.filter { it.isRegularFile() && it.extension == "java" }.sorted().map { source -> buildJsonObject {
                            put("path", leaf.relativize(source).toString().replace('\\', '/')); put("sha256", sha256(source))
                        } }.toList()
                    } }))
                    put("sourceSetArtifacts", JsonArray(extraFingerprints))
                }
            }) + "\n")
            solver = types
            val activeMainRoots = mainRoots.filter { it.isDirectory() }
            mainJavaRoots = activeMainRoots.toSet()
            javaRoots = activeMainRoots + extraRoots
            sharedResources = packaged
            artifacts = jars.toList()
            modules = (document["modules"]?.jsonArray.orEmpty().map { element ->
                val record = element.jsonObject
                fun field(name: String) = record.getValue(name).jsonPrimitive.content
                ResolvedSourceModule(field("group"), field("module"), field("version"), Path.of(field("file")).toAbsolutePath().normalize(),
                    field("configuration"), record["introducedBy"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet())
            }.filter { it.file.isRegularFile() } + substitutedModules).distinctBy { Triple(it.key, it.configuration, it.file) }
            receipt = bound
            PassResult(name, emptyList())
        } catch (failure: Exception) {
            PassResult(name, emptyList(), errors = listOf(failure.message ?: failure.javaClass.simpleName))
        }
    }

    private fun resolutionScratch(projectDir: Path): Path {
        val project = projectDir.toRealPath()
        val parent = Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
        require(!parent.startsWith(project) && generateSequence(parent) { it.parent }.none {
            val marker = it.resolve(".git")
            when {
                Files.notExists(marker, NOFOLLOW_LINKS) -> false
                // Some managed filesystems expose an empty protection directory named .git.
                // A real .git directory has entries; do not read or follow worktree gitfiles.
                Files.isDirectory(marker, NOFOLLOW_LINKS) -> Files.newDirectoryStream(marker).use { entries -> entries.iterator().hasNext() }
                else -> true  // Includes Git worktree files, symlinks and indeterminate markers.
            }
        }) { "Source classpath needs a temporary directory outside the project and any Git worktree: $parent" }
        return Files.createTempDirectory(parent, "modporter-source-classpath-")
    }

    fun parserConfiguration(): ParserConfiguration = ParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.valueOf("JAVA_${profile.javaRelease}"))
        .setSymbolResolver(JavaSymbolSolver(requireNotNull(solver) { "Source classpath has not been resolved" }))

    private fun findJava(releaseMajor: Int): Path {
        val candidates = listOfNotNull(
            System.getenv("MODPORTER_JAVA_${releaseMajor}_HOME"), System.getenv("MODPORTER_BENCHMARK_JAVA${releaseMajor}_HOME"),
            System.getenv("JAVA_HOME_${releaseMajor}_X64"), System.getenv("JAVA_HOME"), System.getProperty("java.home"),
            System.getenv("ProgramFiles")?.let { "$it/Java/jdk-$releaseMajor" }
        ).map { Path.of(it) }
        return candidates.firstOrNull { home ->
            val release = home.resolve("release")
            release.isRegularFile() && Properties().apply { release.inputStream().use { load(it) } }
                .getProperty("JAVA_VERSION", "").trim('"').let { it == "$releaseMajor" || it.startsWith("$releaseMajor.") }
        } ?: throw IllegalArgumentException("Source Java $releaseMajor is required; set MODPORTER_JAVA_${releaseMajor}_HOME")
    }

    /** A JAR built by this build: inside the build root and under a `build` directory (the root's or a subproject's). */
    private fun buildOutput(projectDir: Path, jar: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        return jar.startsWith(root) && root.relativize(jar).any { it.toString() == "build" }
    }

    /** [directory]'s files in a JAR named by their content (sorted entries, fixed times), so the receipt binds the bytes. */
    private fun packDirectory(directory: Path, artifacts: Path): Path {
        val files = Files.walk(directory).use { paths -> paths.filter { it.isRegularFile() }.sorted().toList() }
        val digest = MessageDigest.getInstance("SHA-256")
        for (file in files) {
            digest.update(directory.relativize(file).toString().replace('\\', '/').toByteArray())
            digest.update(0)
            digest.update(sha256(file).toByteArray())
        }
        val tree = digest.digest().joinToString("") { "%02x".format(it) }
        artifacts.createDirectories()
        val jar = artifacts.resolve("dir-$tree.jar")
        if (!jar.exists()) {
            val partial = artifacts.resolve("dir-$tree.jar.partial")
            java.util.zip.ZipOutputStream(Files.newOutputStream(partial)).use { zip ->
                for (file in files) {
                    val entry = java.util.zip.ZipEntry(directory.relativize(file).toString().replace('\\', '/'))
                    entry.time = 0L
                    zip.putNextEntry(entry)
                    Files.copy(file, zip)
                    zip.closeEntry()
                }
            }
            Files.move(partial, jar)
        }
        return jar
    }

    private fun sha256(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(65536)
            while (true) { val size = input.read(buffer); if (size < 0) break; digest.update(buffer, 0, size) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

data class ResolvedMissingJar(val file: Path, val sourceModule: ResolvedSourceModule? = null)

/** One resolved module artifact of the 1.21.1 build: its identity, the configuration that resolved it, and the file. */
data class ResolvedSourceModule(val group: String, val module: String, val version: String, val file: Path, val configuration: String,
    /** The first-level declared modules whose dependency graph brings this one in (empty: unknown). */
    val introducedBy: Set<String> = emptySet()) {
    val key get() = "$group:$module"
}

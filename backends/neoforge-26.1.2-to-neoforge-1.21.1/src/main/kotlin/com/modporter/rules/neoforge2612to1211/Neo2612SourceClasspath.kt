package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ClassLoaderTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.PlatformProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

/**
 * Resolves the real NeoForge 26.1.2 compile classpath on JDK 25 before build files are downgraded.
 * Uses the shared `:engine` init script `/platforms/neoforge/source-classpath.init.gradle`.
 */
class Neo2612SourceClasspath internal constructor(
    private val profile: PlatformProfile,
    private val offline: Boolean,
    private val staging: NeoBackportStagingBuffer? = null
) : ProjectScopedPass {
    constructor(profile: PlatformProfile, offline: Boolean) : this(profile, offline, null)

    override val name = "${profile.platform} source classpath"
    override val order = -2
    override val migratesBuildRoot = true

    private var activeScratch: Path? = null

    var solver: CombinedTypeSolver? = null
        private set
    var loaderVersion: String? = null
        private set
    var javaRoots: List<Path> = emptyList()
        private set
    var artifacts: List<Path> = emptyList()
        private set
    var modules: List<ResolvedModule> = emptyList()
        private set
    var resolved: Boolean = false
        private set

    data class ResolvedModule(
        val group: String,
        val module: String,
        val version: String,
        val file: Path,
        val configuration: String
    ) {
        val key: String get() = "$group:$module"
    }

    override fun finishProject(projectDir: Path) {
        solver = null
        loaderVersion = null
        javaRoots = emptyList()
        artifacts = emptyList()
        modules = emptyList()
        resolved = false
        activeScratch?.let { dir ->
            runCatching {
                Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            }
        }
        activeScratch = null
    }

    fun parserConfiguration(): ParserConfiguration {
        val cfg = ParserConfiguration()
            .setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
        solver?.let { cfg.setSymbolResolver(JavaSymbolSolver(it)) }
        return cfg
    }

    override fun analyze(projectDir: Path): PassResult {
        val hasBuild = hasGradleBuild(projectDir)
        return if (hasBuild) {
            PassResult(
                name, emptyList(),
                notes = listOf(ReportNote("Source classpath", "Dry-run skips live Gradle resolution; run port to bind exact 26.1.2 SDK classpath."))
            )
        } else {
            PassResult(name, emptyList())
        }
    }

    override fun apply(projectDir: Path): PassResult {
        if (!hasGradleBuild(projectDir)) {
            // Pure unit-test fixture without a Gradle wrapper/project.
            return PassResult(name, emptyList())
        }
        val leaf = GradleModLayout.modModule(projectDir)
        val hasWrapper = projectDir.resolve("gradle/wrapper/gradle-wrapper.jar").isRegularFile()
        if (!hasWrapper) {
            return PassResult(
                name, emptyList(),
                notes = listOf(ReportNote("Source classpath", "No gradle-wrapper.jar present; live 26.1.2 classpath resolution skipped."))
            )
        }
        return try {
            val javaHome = findJava(profile.javaRelease)
            val stage = projectDir.resolve(".modporter/source-sdk")
            val scratch = Files.createTempDirectory("modporter-2612-cp-")
            activeScratch = scratch
            var keepScratchForPass = false
            try {
                val init = scratch.resolve("resolve.init.gradle")
                val initStream = javaClass.getResourceAsStream("/platforms/neoforge/source-classpath.init.gradle")
                    ?: error("Missing shared init script /platforms/neoforge/source-classpath.init.gradle")
                init.writeBytes(initStream.use { it.readBytes() })
                val manifest = scratch.resolve("classpath-current.json")
                val taskPrefix = projectDir.toAbsolutePath().normalize().relativize(leaf.toAbsolutePath().normalize())
                    .joinToString(":").takeIf { it.isNotEmpty() }?.let { ":$it:" } ?: ":"
                val args = mutableListOf(
                    "--init-script", init.toAbsolutePath().toString(),
                    "${taskPrefix}modporterSourceClasspath",
                    "-Dmodporter.sourceClasspathOutput=${manifest.toAbsolutePath()}",
                    "-Dorg.gradle.java.home=$javaHome",
                    "--console=plain", "--no-daemon", "--no-configuration-cache", "--no-build-cache"
                )
                if (offline) args += "--offline"
                val log = Files.createFile(scratch.resolve("resolve-current.log"))
                val proc = buildGradleProcess(projectDir, args, javaHome)
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile())
                    .start()
                if (!proc.waitFor(30, TimeUnit.MINUTES)) {
                    proc.descendants().forEach { it.destroyForcibly() }
                    proc.destroyForcibly()
                    error("Source classpath resolution timed out after 30 minutes; see $log")
                }
                require(proc.exitValue() == 0 && Files.isRegularFile(manifest, NOFOLLOW_LINKS)) {
                    val tail = runCatching { log.readLines().takeLast(30).joinToString("\n") }.getOrDefault("")
                    "Source classpath resolution failed (exit ${proc.exitValue()}); log tail:\n$tail"
                }
                val doc = Json.parseToJsonElement(manifest.readText()).jsonObject
                val version = doc.getValue("loaderVersion").jsonPrimitive.content
                require(version.startsWith("${profile.coordinate.minecraft}.")) {
                    "Resolved NeoForge $version does not match ${profile.platform}"
                }
                loaderVersion = version
                if (staging != null) {
                    for (f in listOf(init, manifest, log)) {
                        staging.stageBinaryWrite(stage.resolve(f.fileName), f.readBytes(), allowOverwrite = true)
                    }
                } else {
                    Files.createDirectories(stage)
                    for (f in listOf(init, manifest, log)) {
                        Files.copy(f, stage.resolve(f.fileName), REPLACE_EXISTING)
                    }
                }
                val types = CombinedTypeSolver()
                val cfg = ParserConfiguration()
                    .setTabSize(1)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
                    .setSymbolResolver(JavaSymbolSolver(types))
                val roots = doc.getValue("sourceRoots").jsonArray.map {
                    Path.of(it.jsonPrimitive.content).toAbsolutePath().normalize()
                }
                roots.filter { it.isDirectory() }.forEach { types.add(JavaParserTypeSolver(it, cfg)) }
                javaRoots = roots
                val jars = mutableListOf<Path>()
                for (elem in doc.getValue("classpath").jsonArray) {
                    val original = Path.of(elem.jsonPrimitive.content).toAbsolutePath().normalize()
                    if (!original.exists() || !original.isRegularFile() || original.extension != "jar") continue
                    val owned = if (original.startsWith(projectDir.toAbsolutePath().normalize()) &&
                        projectDir.relativize(original).any { it.toString() == "build" }
                    ) {
                        val h = sha256(original)
                        if (staging != null) {
                            val scratchCopy = scratch.resolve("artifacts/$h.jar")
                            scratchCopy.parent.createDirectories()
                            if (!scratchCopy.exists()) Files.copy(original, scratchCopy)
                            keepScratchForPass = true
                            scratchCopy
                        } else {
                            val copy = stage.resolve("artifacts/$h.jar")
                            copy.parent.createDirectories()
                            if (!copy.exists()) Files.copy(original, copy)
                            copy
                        }
                    } else original
                    types.add(JarTypeSolver(owned))
                    jars.add(owned)
                }
                types.add(ReflectionTypeSolver())
                types.add(ClassLoaderTypeSolver(ClassLoader.getPlatformClassLoader()))
                artifacts = jars
                modules = doc["modules"]?.jsonArray.orEmpty().map { element ->
                    val record = element.jsonObject
                    fun field(k: String) = record.getValue(k).jsonPrimitive.content
                    ResolvedModule(
                        group = field("group"),
                        module = field("module"),
                        version = field("version"),
                        file = Path.of(field("file")).toAbsolutePath().normalize(),
                        configuration = field("configuration")
                    )
                }.filter { it.file.isRegularFile() }
                solver = types
                resolved = true
                PassResult(
                    name, emptyList(),
                    notes = listOf(ReportNote("Source classpath", "Resolved NeoForge $version with ${jars.size} JARs and ${roots.size} source roots."))
                )
            } finally {
                if (!keepScratchForPass) {
                    runCatching {
                        Files.walk(scratch).use { s -> s.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
                    }
                    if (activeScratch == scratch) activeScratch = null
                }
            }
        } catch (ex: Exception) {
            PassResult(name, emptyList(), errors = listOf("Source classpath resolution failed: ${ex.message ?: ex.javaClass.simpleName}"))
        }
    }

    private fun hasGradleBuild(root: Path): Boolean =
        Files.isRegularFile(root.resolve("build.gradle")) || Files.isRegularFile(root.resolve("build.gradle.kts"))

    private fun buildGradleProcess(projectDir: Path, args: List<String>, javaHome: Path): ProcessBuilder {
        val wrapperJar = projectDir.resolve("gradle/wrapper/gradle-wrapper.jar")
        val javaExe = javaHome.resolve("bin").resolve(if (isWindows()) "java.exe" else "java")
        val nativeAccess = if (profile.javaRelease >= 25) listOf("--enable-native-access=ALL-UNNAMED") else emptyList()
        val cmd = listOf(javaExe.toString()) + nativeAccess + listOf(
            "-Xmx2g",
            "-cp", wrapperJar.toString(),
            "org.gradle.wrapper.GradleWrapperMain"
        ) + args
        val pb = ProcessBuilder(cmd).directory(projectDir.toFile())
        pb.environment()["JAVA_HOME"] = javaHome.toString()
        pb.environment()["PATH"] = "${javaHome.resolve("bin")}${File.pathSeparator}${pb.environment()["PATH"].orEmpty()}"
        pb.environment()["JAVA_TOOL_OPTIONS"] = mergeJavaToolOptions(pb.environment()["JAVA_TOOL_OPTIONS"])
        return pb
    }

    companion object {
        internal const val LOCALE_JAVA_TOOL_OPTIONS = "-Duser.language=en -Duser.country=US"

        internal fun mergeJavaToolOptions(existing: String?, localeOpts: String = LOCALE_JAVA_TOOL_OPTIONS): String {
            val base = existing.orEmpty().trim()
            if (base.isEmpty()) return localeOpts
            val additions = localeOpts.split(Regex("\\s+")).filter { it.isNotEmpty() && it !in base }
            return if (additions.isEmpty()) base else "$base ${additions.joinToString(" ")}"
        }
        private fun isWindows(): Boolean = System.getProperty("os.name").lowercase().contains("win")

        fun findJava(major: Int): Path {
            val candidates = listOfNotNull(
                System.getenv("MODPORTER_JAVA_${major}_HOME"),
                System.getenv("MODPORTER_BENCHMARK_JAVA${major}_HOME"),
                System.getenv("JAVA_HOME_${major}_X64"),
                System.getenv("MODPORTER_GATE_JAVA_${major}_HOME"),
                System.getenv("JAVA_HOME"),
                System.getProperty("java.home"),
                System.getenv("ProgramFiles")?.let { "$it/Java/jdk-$major" }
            )
            for (raw in candidates) {
                if (raw.isBlank()) continue
                val home = Path.of(raw)
                val release = home.resolve("release")
                if (!Files.isRegularFile(release)) continue
                val props = Properties().apply { Files.newInputStream(release).use { load(it) } }
                val ver = props.getProperty("JAVA_VERSION")?.trim('"') ?: continue
                if (ver == "$major" || ver.startsWith("$major.")) return home.toRealPath()
            }
            error("Could not locate JDK $major installation; set MODPORTER_JAVA_${major}_HOME")
        }

        private fun sha256(file: Path): String {
            val md = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { s ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

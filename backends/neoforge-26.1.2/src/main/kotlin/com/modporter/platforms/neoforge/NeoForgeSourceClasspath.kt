package com.modporter.platforms.neoforge

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.*
import com.modporter.platforms.PlatformProfile
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

/** Resolve the real source classpath before its Gradle profile is migrated. */
class NeoForgeSourceClasspath(
    private val profile: PlatformProfile,
    private val offline: Boolean,
    private val required: (Path) -> Boolean
) : ProjectScopedPass {
    override val name = "${profile.platform} source classpath"
    override val order = -2
    override val migratesBuildRoot = true
    var solver: CombinedTypeSolver? = null
        private set
    var receipt: Path? = null
        private set
    override fun finishProject(projectDir: Path) { solver = null }
    override fun analyze(projectDir: Path) = PassResult(name, emptyList(), errors = if (required(GradleModLayout.modModule(projectDir))) listOf(
        "Typed API analysis needs a source classpath receipt produced in an output project; use port to prepare it without changing the original input") else emptyList())
    override fun apply(projectDir: Path): PassResult {
        return try {
            if (!required(GradleModLayout.modModule(projectDir))) return PassResult(name, emptyList())
            val javaHome = findJava(profile.javaRelease)
            val stage = projectDir.resolve(".modporter/source-sdk")
            stage.createDirectories()
            val init = stage.resolve("resolve.init.gradle")
            init.writeBytes(requireNotNull(javaClass.getResourceAsStream("/platforms/neoforge/source-classpath.init.gradle")).use { it.readBytes() })
            val manifest = stage.resolve("classpath-current.json")
            val leaf = GradleModLayout.modModule(projectDir)
            val taskPrefix = projectDir.toAbsolutePath().normalize().relativize(leaf.toAbsolutePath().normalize())
                .joinToString(":").takeIf { it.isNotEmpty() }?.let { ":$it:" } ?: ""
            val windows = System.getProperty("os.name").startsWith("Windows")
            val canonical = projectDir.resolve("mod-build.ps1")
            val pythonEntry = projectDir.resolve("scripts/run_gradle.py")
            // The project-owned Python entry performs the same canonical preflight, and
            // preserves -D values containing Windows drive colons and spaces.
            val command = if (pythonEntry.exists()) mutableListOf(if (windows) "python" else "python3", "-B", pythonEntry.toAbsolutePath().toString(), "gradle")
                else if (canonical.exists()) mutableListOf("pwsh", "-NoProfile", "-File", canonical.toAbsolutePath().toString(), "gradle")
                else if (windows) mutableListOf("cmd.exe", "/d", "/c", projectDir.resolve("gradlew.bat").toAbsolutePath().toString())
                else mutableListOf("sh", projectDir.resolve("gradlew").toAbsolutePath().toString())
            command += listOf("--init-script", init.toAbsolutePath().toString(), "${taskPrefix}modporterSourceClasspath",
                "-Dmodporter.sourceClasspathOutput=${manifest.toAbsolutePath()}", "-Dorg.gradle.java.home=$javaHome", "--console=plain", "--no-daemon")
            if (offline) command += "--offline"
            val log = stage.resolve("resolve-current.log")
            val builder = ProcessBuilder(command).directory(projectDir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile())
            builder.environment()["JAVA_HOME"] = javaHome.toString()
            builder.environment()["PATH"] = javaHome.resolve("bin").toString() + java.io.File.pathSeparator + System.getenv("PATH").orEmpty()
            val process = builder.start()
            if (!process.waitFor(600, TimeUnit.SECONDS)) {
                process.descendants().forEach { it.destroy() }
                process.destroy()
                error("Source classpath resolution timed out; see $log")
            }
            require(process.exitValue() == 0 && manifest.exists()) { "Source classpath resolution failed; see $log" }
            val document = Json.parseToJsonElement(manifest.readText()).jsonObject
            val loaderVersion = document.getValue("loaderVersion").jsonPrimitive.content
            val game = profile.coordinate.minecraft
            val loaderPrefix = if (game.startsWith("1.")) game.removePrefix("1.") + "." else game + "."
            require(loaderVersion.startsWith(loaderPrefix)) { "Resolved NeoForge $loaderVersion does not match ${profile.platform}" }
            val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.valueOf("JAVA_${profile.javaRelease}"))
            val types = CombinedTypeSolver()
            configuration.setSymbolResolver(JavaSymbolSolver(types))
            document.getValue("sourceRoots").jsonArray.map { Path.of(it.jsonPrimitive.content) }.filter { it.isDirectory() }
                .forEach { types.add(JavaParserTypeSolver(it, configuration)) }
            val fingerprints = mutableListOf<JsonObject>()
            for (element in document.getValue("classpath").jsonArray) {
                val original = Path.of(element.jsonPrimitive.content).toAbsolutePath().normalize()
                require(original.exists()) { "Resolved classpath member is missing: $original" }
                require(original.isRegularFile() && original.extension == "jar") { "Source classpath directory needs a compiled-artifact adapter: $original" }
                val hash = sha256(original)
                val owned = if (original.startsWith(projectDir.toAbsolutePath().normalize().resolve("build"))) {
                    val copy = stage.resolve("artifacts/$hash.jar")
                    copy.parent.createDirectories()
                    if (!copy.exists()) Files.copy(original, copy)
                    require(sha256(copy) == hash)
                    copy
                } else original
                types.add(JarTypeSolver(owned))
                fingerprints += buildJsonObject { put("path", owned.toString()); put("sha256", hash) }
            }
            types.add(ReflectionTypeSolver())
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
                put("module", document.getValue("project"))
                put("artifacts", JsonArray(fingerprints))
            }) + "\n")
            solver = types
            receipt = bound
            PassResult(name, emptyList())
        } catch (failure: Exception) {
            PassResult(name, emptyList(), errors = listOf(failure.message ?: failure.javaClass.simpleName))
        }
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

    private fun sha256(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(65536)
            while (true) { val size = input.read(buffer); if (size < 0) break; digest.update(buffer, 0, size) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

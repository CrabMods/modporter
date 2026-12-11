package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

/**
 * The inputs of the migrated mod module's main Java compile task, as the project's own build resolves them (see
 * `target-compile-inputs.init.gradle`): the task's sources, classpath and options, and the compiler of the build's own
 * toolchain.
 */
internal data class Neo2612CompileInputs(
    val task: String,
    val sources: List<Path>,
    val classpath: List<Path>,
    val sourcepath: List<Path>?,
    val release: Int?,
    val sourceCompatibility: String?,
    val targetCompatibility: String?,
    val encoding: String?,
    val compilerArgs: List<String>,
    val failOnError: Boolean,
    val javaHome: Path,
    /** The test source set's compile task, sources and classpath without the main output (null without a test source set). */
    val testTask: String? = null,
    val testSources: List<Path>? = null,
    val testClasspath: List<Path>? = null
)

/** One javac diagnostic of the error kind: its source file (null for a diagnostic without a position), line and message. */
internal data class Neo2612CompileError(val file: Path?, val line: Long, val message: String)

internal data class Neo2612CompileOutcome(val errors: List<Neo2612CompileError>, val warnings: Int, val javaVersion: String, val javaHome: String)

/** Compiles [Neo2612CompileInputs] with exactly the given javac options; writes only to [stage]. */
internal fun interface Neo2612TargetCompiler {
    fun compile(inputs: Neo2612CompileInputs, options: List<String>, stage: Path): Neo2612CompileOutcome
}

/**
 * Final gate of the 1.21.1 -> 26.1.2 port: the migrated main sources must compile against the resolved 26.1.2 compile
 * classpath. Rules are registered item by item (type renames, member renames, families), and nothing else checks that
 * every vanilla or NeoForge type and member the migrated code references exists in 26.1.2 with the used signature; a
 * port could report no gate while its compile fails. This pass compiles the migrated sources with the javac of the
 * build's own toolchain (a Java 25 JDK, run as a separate process because the port runs on an older Java), with
 * `-proc:none` and the compile task's own sources, classpath (including port-catalog candidates the build depends on)
 * and options; class files are discarded, nothing is written to the project. Every javac error becomes a gate with
 * its file, line and verbatim message.
 *
 * - Earlier gates (errors or skipped shapes of the passes before it, including a pass that aborted the pipeline): the
 *   port already fails and javac would only add cascades, so javac does not run; the report says so.
 * - No Java 25 to run the build, no resolvable compile classpath or toolchain compiler, or a compiler failure: the
 *   gate fails closed ("compile gate could not run: ..."), never a silent skip.
 */
class Neo2612TargetCompileGate internal constructor(
    private val resolveInputs: (Path) -> Neo2612CompileInputs,
    private val compiler: Neo2612TargetCompiler,
    private val candidates: () -> List<PinnedPortCandidate> = { emptyList() }
) : OutcomeGatePass {
    constructor(offline: Boolean, catalog: PortCandidateCatalog, target: PlatformCoordinate) : this(
        { project -> Neo2612TargetCompileInputs.resolve(project, offline) }, Neo2612ProbeCompiler, { catalog.verifyFor(target) })

    override val name = "NeoForge 26.1.2 target compile gate"
    override val order = 5

    override fun analyze(projectDir: Path) = analyze(projectDir, emptyList())
    override fun apply(projectDir: Path) = apply(projectDir, emptyList())

    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult =
        notRun(precedingResults) ?: PassResult(name, emptyList(), notes = listOf(note("compile gate not run: a dry run writes no migrated sources")))

    override fun apply(projectDir: Path, precedingResults: List<PassResult>): PassResult {
        notRun(precedingResults)?.let { return it }
        val resolved = try {
            resolveInputs(projectDir)
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("compile gate could not run: ${failure.message ?: failure.javaClass.name}"))
        }
        // A library's test mod is what its gate runs (the route's library gate); it compiles with the main sources.
        val testMod = try { testModInputs(projectDir, resolved) } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("compile gate could not run: ${failure.message ?: failure.javaClass.name}"))
        }
        val inputs = testMod ?: resolved
        if (inputs.sources.isEmpty()) return PassResult(name, emptyList(), notes = listOf(note("${inputs.task} has no Java sources; nothing to compile")))
        inputs.sources.firstOrNull { it.fileName.toString() == "module-info.java" }?.let {
            return PassResult(name, emptyList(), errors = listOf("compile gate could not run: the main source set is modular ($it); module path inference is not reproduced"))
        }
        val outcome = try {
            compiler.compile(inputs, javacOptions(inputs), projectDir.resolve(STAGE))
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("compile gate could not run: ${failure.message ?: failure.javaClass.name}"))
        }
        val errors = outcome.errors.map { error ->
            val location = error.file?.let { display(projectDir, it) + ":" + error.line } ?: "(no source position)"
            "$location: error: ${error.message}"
        }
        val notes = mutableListOf(note("javac ${outcome.javaVersion} of the build's own toolchain (${outcome.javaHome}) compiled ${inputs.sources.size} " +
            "sources of ${inputs.task} against ${inputs.classpath.size} classpath entries with -proc:none and the task's options " +
            "(${optionSummary(inputs)}); class files discarded: ${outcome.errors.size} errors, ${outcome.warnings} warnings" +
            if (!inputs.failOnError) "; the task sets failOnError=false, its errors still gate the port" else ""))
        catalogNote(inputs)?.let { notes += it }
        if (testMod != null) notes += note("${resolved.testTask} (the library's test mod, src/test/resources/META-INF/neoforge.mods.toml) compiled with " +
            "${resolved.task}: ${resolved.testSources.orEmpty().size} test sources on the test compile classpath without the main output")
        return PassResult(name, emptyList(), errors = errors, notes = notes)
    }

    /**
     * For a library (no mod of its own) whose test source set is its test mod: the main and test sources in one compile, on
     * the main compile classpath plus the test compile classpath (whose main output the main sources stand for).
     */
    private fun testModInputs(projectDir: Path, inputs: Neo2612CompileInputs): Neo2612CompileInputs? {
        if (!ClientContracts.isLibrary(projectDir)) return null
        if (!projectDir.resolve("src/test/resources/META-INF/neoforge.mods.toml").isRegularFile()) return null
        val sources = inputs.testSources?.takeIf { it.isNotEmpty() } ?: return null
        val classpath = requireNotNull(inputs.testClasspath) { "the test mod's compile classpath was not resolved" }
        return inputs.copy(task = "${inputs.task} + ${inputs.testTask}", sources = inputs.sources + sources,
            classpath = (inputs.classpath + classpath).distinct())
    }

    private fun notRun(preceding: List<PassResult>): PassResult? {
        val gates = preceding.sumOf { it.errorCount + it.skipped.size }
        if (gates == 0) return null
        return PassResult(name, emptyList(), notes = listOf(note("compile gate not run: $gates gates")))
    }

    private fun note(text: String) = ReportNote(SECTION, text)

    /** The port-catalog candidates the compile classpath resolved (the build's own dependency declarations decide it). */
    private fun catalogNote(inputs: Neo2612CompileInputs): ReportNote? {
        val pinned = candidates()
        if (pinned.isEmpty()) return null
        val byName = inputs.classpath.groupBy { it.fileName.toString() }
        val present = pinned.filter { pin -> byName[pin.artifact.fileName.toString()].orEmpty().any { sha256(it).equals(pin.entry.sha256, ignoreCase = true) } }
        val listed = pinned.joinToString { pin -> pin.entry.coordinate + if (pin in present) " (on the compile classpath, sha256 ${pin.entry.sha256.take(16)})" else " (not declared by this build)" }
        return note("port catalog candidates: $listed")
    }

    private fun optionSummary(inputs: Neo2612CompileInputs) = buildList {
        add(inputs.release?.let { "--release $it" } ?: "-source ${inputs.sourceCompatibility} -target ${inputs.targetCompatibility}")
        inputs.encoding?.let { add("-encoding $it") }
        val args = filteredCompilerArgs(inputs.compilerArgs)
        if (args.isNotEmpty()) add("compilerArgs " + args.joinToString(" "))
    }.joinToString(", ")

    companion object {
        const val SECTION = "Target compile gate"
        /** The port's own scratch in the output project, beside the 26.1.2 runtime closure stage. */
        const val STAGE = ".modporter/target-compile"

        /** Compile task options whose value is the next argument and which the gate replaces (outputs, processors, error limit). */
        private val replacedWithValue = setOf("-d", "-s", "-h", "-processor", "-processorpath", "--processor-path", "--processor-module-path", "-Xmaxerrs")

        internal fun filteredCompilerArgs(args: List<String>): List<String> {
            val out = mutableListOf<String>()
            var index = 0
            while (index < args.size) {
                val arg = args[index]
                when {
                    arg in replacedWithValue -> index++
                    arg.startsWith("-proc:") -> Unit
                    else -> out += arg
                }
                index++
            }
            return out
        }

        /**
         * The javac options of the compile task as Gradle's JavaCompilerArgumentsBuilder forms them (`--release` when set,
         * else `-source`/`-target`; the encoding; an explicit, possibly empty, classpath and source path), then
         * `-proc:none`, the task's own compiler arguments without output, processor and error-limit options, and an error
         * limit that reports every error.
         */
        internal fun javacOptions(inputs: Neo2612CompileInputs): List<String> = buildList {
            if (inputs.release != null) addAll(listOf("--release", inputs.release.toString()))
            else {
                inputs.sourceCompatibility?.let { addAll(listOf("-source", it)) }
                inputs.targetCompatibility?.let { addAll(listOf("-target", it)) }
            }
            inputs.encoding?.let { addAll(listOf("-encoding", it)) }
            addAll(listOf("-classpath", inputs.classpath.joinToString(java.io.File.pathSeparator) { it.toString() }))
            addAll(listOf("-sourcepath", inputs.sourcepath.orEmpty().joinToString(java.io.File.pathSeparator) { it.toString() }))
            add("-proc:none")
            addAll(filteredCompilerArgs(inputs.compilerArgs))
            addAll(listOf("-Xmaxerrs", "1000000"))
        }

        internal fun display(project: Path, file: Path): String {
            val base = project.toAbsolutePath().normalize()
            val absolute = file.toAbsolutePath().normalize()
            val root = Neo2612TargetRuntime.buildRoot(base)
            return when {
                absolute.startsWith(base) -> base.relativize(absolute).toString()
                absolute.startsWith(root) -> root.relativize(absolute).toString()
                else -> absolute.toString()
            }.replace('\\', '/')
        }

        private fun sha256(path: Path): String = Files.newInputStream(path).use { stream ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65536)
            while (true) { val count = stream.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Resolves [Neo2612CompileInputs] for the migrated mod module through the project's own Gradle entry, run on Java 25
 * from the build root like [Neo2612TargetRuntime]: the init script registers its task only in the project whose
 * directory is the module, and the record must answer for that module and this run's nonce.
 */
internal object Neo2612TargetCompileInputs {
    const val SCHEMA = "modporter.target-compile-inputs.v1"
    const val TASK = "modporterTargetCompileInputs"

    fun resolve(project: Path, offline: Boolean): Neo2612CompileInputs {
        val gradleJava = Neo2612TargetRuntime.javaHome(25)
        val stage = project.resolve(Neo2612TargetCompileGate.STAGE)
        stage.createDirectories()
        val init = stage.resolve("compile-inputs.init.gradle")
        init.writeBytes(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/target-compile-inputs.init.gradle")).use { it.readBytes() })
        val output = stage.resolve("compile-inputs.json")
        val nonce = UUID.randomUUID().toString()
        val (root, command) = invocation(project, init, output, nonce, gradleJava, offline)
        val log = stage.resolve("compile-inputs.log")
        val builder = ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).redirectOutput(log.toFile())
        builder.environment()["JAVA_HOME"] = gradleJava.toString()
        builder.environment()["PATH"] = gradleJava.resolve("bin").toString() + java.io.File.pathSeparator + System.getenv("PATH").orEmpty()
        val process = builder.start()
        if (!process.waitFor(1200, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroy() }
            process.destroy()
            error("26.1.2 compile input resolution timed out; see $log")
        }
        require(process.exitValue() == 0 && output.exists()) { "26.1.2 compile input resolution failed (exit ${process.exitValue()}); see $log" }
        return parse(output.readText(), project, nonce)
    }

    /** The Gradle command resolving [module]'s compile inputs, run from the returned build root. */
    fun invocation(module: Path, init: Path, output: Path, nonce: String, javaHome: Path, offline: Boolean): Pair<Path, List<String>> {
        val root = Neo2612TargetRuntime.buildRoot(module)
        val command = Neo2612TargetRuntime.gradleCommand(root)
        command += listOf("--init-script", init.toAbsolutePath().toString(), TASK,
            "-Dmodporter.targetCompileProject=${module.toAbsolutePath().normalize()}",
            "-Dmodporter.targetCompileOutput=${output.toAbsolutePath()}", "-Dmodporter.targetCompileNonce=$nonce",
            "-Dorg.gradle.java.home=$javaHome", "--console=plain", "--no-daemon", "--no-build-cache")
        if (offline) command += "--offline"
        return root to command
    }

    fun parse(record: String, module: Path, nonce: String): Neo2612CompileInputs {
        val document = Json.parseToJsonElement(record).jsonObject
        require(document.getValue("schema").jsonPrimitive.content == SCHEMA) { "Unknown compile input record schema" }
        require(document.getValue("nonce").jsonPrimitive.content == nonce) { "The compile input record is not this run's" }
        val resolvedDir = Path.of(document.getValue("projectDir").jsonPrimitive.content).toAbsolutePath().normalize()
        require(resolvedDir.toRealPath() == module.toAbsolutePath().normalize().toRealPath()) {
            "26.1.2 compile input resolution answered for ${document["project"]} at $resolvedDir instead of the mod module $module"
        }
        fun string(key: String) = document[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
        fun paths(key: String) = document[key]?.takeUnless { it is JsonNull }?.jsonArray?.map { Path.of(it.jsonPrimitive.content) }
        val javaHome = requireNotNull(string("javaHome")) { "${string("task")} has no toolchain Java compiler" }.let { Path.of(it) }
        val launcher = javaHome.resolve("bin").resolve(if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
        require(launcher.isRegularFile()) { "The toolchain Java compiler of ${string("task")} has no launcher at $launcher" }
        return Neo2612CompileInputs(
            task = requireNotNull(string("task")),
            sources = requireNotNull(paths("sources")),
            classpath = requireNotNull(paths("classpath")),
            sourcepath = paths("sourcepath"),
            release = document["release"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull,
            sourceCompatibility = string("sourceCompatibility"),
            targetCompatibility = string("targetCompatibility"),
            encoding = string("encoding"),
            compilerArgs = document.getValue("compilerArgs").jsonArray.map { it.jsonPrimitive.content },
            failOnError = document["failOnError"]?.jsonPrimitive?.booleanOrNull ?: true,
            javaHome = javaHome,
            testTask = string("testTask"),
            testSources = paths("testSources"),
            testClasspath = paths("testClasspath"))
    }
}

/**
 * Runs `TargetCompileProbe` (a single-file source program from the backend resources) on the inputs' toolchain JDK: it
 * compiles with that JDK's system Java compiler and a discarding output file manager, and reports every diagnostic.
 * Its inputs, output and log live in the stage; the launcher runs with English diagnostics.
 */
internal object Neo2612ProbeCompiler : Neo2612TargetCompiler {
    override fun compile(inputs: Neo2612CompileInputs, options: List<String>, stage: Path): Neo2612CompileOutcome {
        stage.createDirectories()
        val source = stage.resolve("TargetCompileProbe.java")
        source.writeBytes(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/TargetCompileProbe.java.txt")).use { it.readBytes() })
        val listing = stage.resolve("compile-probe.inputs")
        listing.writeText((options.map { "option\t$it" } + inputs.sources.map { "source\t${it.toAbsolutePath()}" }).onEach {
            require('\n' !in it && '\r' !in it) { "A compile input contains a line break: $it" }
        }.joinToString("\n", postfix = "\n"))
        val output = stage.resolve("compile-probe.json")
        val log = stage.resolve("compile-probe.log")
        val nonce = UUID.randomUUID().toString()
        val executable = inputs.javaHome.resolve("bin").resolve(if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
        val command = listOf(executable.toString(), "-Xmx3g", "-Duser.language=en", "-Duser.country=US", source.toString(),
            listing.toString(), output.toString(), nonce)
        val process = ProcessBuilder(command).directory(stage.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        if (!process.waitFor(1800, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroy() }
            process.destroy()
            error("javac timed out; see $log")
        }
        require(process.exitValue() == 0 && output.exists()) { "javac failed to run (exit ${process.exitValue()}); see $log" }
        val document = Json.parseToJsonElement(output.readText()).jsonObject
        require(document.getValue("schema").jsonPrimitive.content == "modporter.target-compile-probe.v1" &&
            document.getValue("nonce").jsonPrimitive.content == nonce) { "The compile probe output is not this run's; see $log" }
        val diagnostics = document.getValue("diagnostics").jsonArray.map { it.jsonObject }
        val errors = diagnostics.filter { it.kind() == "ERROR" }.map { diagnostic ->
            Neo2612CompileError(diagnostic["source"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content?.let { Path.of(it) },
                diagnostic.getValue("line").jsonPrimitive.long, diagnostic.getValue("message").jsonPrimitive.content)
        }
        val success = document.getValue("success").jsonPrimitive.boolean
        // javac reports failure exactly when it reported an error.
        require(success == errors.isEmpty()) { "javac reported success=$success with ${errors.size} errors; see $output" }
        return Neo2612CompileOutcome(errors, diagnostics.count { it.kind() in setOf("WARNING", "MANDATORY_WARNING") },
            document.getValue("javaVersion").jsonPrimitive.content, document.getValue("javaHome").jsonPrimitive.content)
    }

    private fun JsonObject.kind() = getValue("kind").jsonPrimitive.content
}

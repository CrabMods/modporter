package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.platforms.PlatformProfiles
import com.modporter.platforms.ProjectInspector
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import kotlin.io.path.invariantSeparatorsPathString

/** Explicit developer lane for this incomplete route. It is not the strict dispatcher. */
internal object NeoBackportDeveloper {
    const val ROUTE = "neoforge-26.1.2-to-neoforge-1.21.1"
    private const val PACK = "neoforge2612-neoforge1211"
    private const val RECEIPT = ".modporter/h1-developer-receipt.txt"
    private const val LOG = ".modporter/h1-developer-build.log"
    private const val FILE_LIMIT = 1_048_576L

    data class Outcome(val status: String, val details: List<String>, val output: Path? = null, val stage: Path? = null) {
        val built get() = status == "BUILT_NOT_STRICT"
        fun text() = buildString {
            appendLine("Developer backport: " + ROUTE)
            appendLine("Status: " + status)
            appendLine("Native dedicated, GameTest, client and strict acceptance: NOT RUN")
            output?.let { appendLine("Output: " + it) }
            stage?.let { appendLine("Retained diagnostic staging, not a migration output: " + it) }
            details.forEach { appendLine(it) }
        }
    }

    data class Request(val src: Path, val out: Path, val javaHome: Path?, val dryRun: Boolean)

    fun execute(request: Request): Outcome {
        val root = request.src.toRealPath()
        val requested = request.out.toAbsolutePath().normalize()
        require(requested.fileName != null && Files.isDirectory(requested.parent, NOFOLLOW_LINKS)) {
            "--developer-backport requires an existing ordinary output parent; give a private work directory"
        }
        val parent = requested.parent.toRealPath()
        val out = parent.resolve(requested.fileName)
        require(!out.startsWith(root) && !root.startsWith(out) && !Files.exists(out, NOFOLLOW_LINKS)) {
            "--developer-backport requires a fresh output distinct from the source project"
        }
        val route = requireNotNull(MigrationRoutes.get(ROUTE))
        require(route.status == RouteStatus.PLANNED && route.rulePacks == listOf(PACK))
        val inspection = ProjectInspector.inspect(root)
        require(inspection.resolve(route.source) == route.source)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target), inspection.evidence)
        val details = sourceProfile(context.source, context.target).toMutableList()
        // Preserve the input directory name for Gradle builds that infer rootProject.name.
        // Keep its parent private and on the same filesystem for atomic publication.
        val workspace = Files.createTempDirectory(parent, ".modporter-backport-development-")
        val stage = workspace.resolve(root.fileName)
        var retain = false
        var active: Process? = null
        try {
            ProjectCopy.copy(root, stage)
            require(GradleModLayout.modModule(stage) == stage) {
                "Developer H1 supports one loader build root; multiple module outputs require an explicit artifact contract"
            }
            val metadata = BackportMetadataPass(route.source, route.target).analyze(stage)
            val javaPlan = NeoBackportH1Java.developerPlan(stage, route.id, BackportIdentifierPass().analyze(stage), metadata)
            val recipes = RulePacks.create(PACK, context, PipelineOptions(offline = true)).map {
                if (it is NeoBackport1211RecipePass && javaPlan.recipeResultIdentity != null)
                    NeoBackport1211RecipePass(javaPlan.recipeResultIdentity).analyze(stage)
                else it.analyze(stage)
            }
            val dependencies = NeoBackportDependencies.propose(stage, BackportNeoBuildPass(changeWrapper = false).analyze(stage))
            val data = NeoBackportGatherData.propose(stage, metadata, javaPlan.java, dependencies.build)
            val collected = listOf(dependencies.build, javaPlan.java, metadata, data) +
                recipes +
                inspectUnsupportedNativeScopes(stage, context, dependencies.reportedLines)
            val wrapper = runCatching { NeoBackportWrapperPlan(context.source, context.target).plan(stage) }
            for (pass in collected) {
                details += pass.passName + ": " + pass.changeCount + " proposed edits, " + pass.errors.size +
                    " unsupported, " + pass.skipped.size + " unresolved"
                details += pass.notes.filter { it.section == NeoBackportManualBreak.SECTION || it.section == NeoBackportClientPayload.SECTION || it.section == NeoBackportPlayerOverlay.SECTION ||
                    it.section == NeoBackportAssembly.SECTION || it.section == NeoBackportTagScalar.SECTION ||
                    it.section == NeoBackportTagSwitch.SECTION || it.section == NeoBackportTagKeys.SECTION ||
                    it.section == NeoBackportRecipeCallbacks.SECTION || it.section == NeoBackportRecipeOutputId.SECTION ||
                    it.section == NeoBackportResourceKey.SECTION || it.section == NeoBackportFluidValue.SECTION || it.section == NeoBackportNativeImports.SECTION }.map { "  " + it.text }
                details += (pass.errors + pass.skipped).map { "  " + it.replace(stage.toString() + "/", "") }
            }
            if (wrapper.isFailure) details += "Gradle wrapper: " + wrapper.exceptionOrNull()?.message
            else details += "Gradle wrapper: exact official source/target archives and checksum pins"
            if (collected.any { it.errors.isNotEmpty() || it.skipped.isNotEmpty() } || wrapper.isFailure) {
                return Outcome("SOURCE_BLOCKED_NOT_BUILT", details)
            }
            val wrapperEdit = wrapper.getOrThrow()
            val changes = collected.flatMap { it.changes } + Change(
                wrapperEdit.file, 1, "Use the verified target Gradle distribution and checksum",
                wrapperEdit.before, wrapperEdit.after, Confidence.HIGH, "backport-target-gradle-wrapper"
            )
            val paths = changes.map { it.file }
            require(paths.distinct().size == paths.size) { "Two developer rules own the same file; a merged proof is required" }
            require(changes.all { it.confidence == Confidence.HIGH }) { "Non-deterministic developer edit cannot advance" }
            for (edit in changes) {
                require(edit.file.startsWith(stage) && Files.isRegularFile(edit.file, NOFOLLOW_LINKS) &&
                    Files.readString(edit.file) == edit.before) { "Staged edit preimage changed: " + stage.relativize(edit.file) }
                if (edit.before != edit.after) details += "  edit " + stage.relativize(edit.file).invariantSeparatorsPathString +
                    " (" + edit.ruleId + ")"
            }
            if (request.dryRun) return Outcome("SOURCE_PREVIEW_NOT_BUILT", details)
            val java = requireNotNull(request.javaHome) { "Use --java-home with a full Java 21 JDK for the developer build" }.toRealPath()
            require(Files.isRegularFile(java.resolve("bin/java")) && Files.isRegularFile(java.resolve("bin/javac")) &&
                Files.isRegularFile(java.resolve("release"))) { "Developer H1 requires a full Java 21 JDK" }
            val version = Files.readAllLines(java.resolve("release")).singleOrNull { it.startsWith("JAVA_VERSION=") }
                ?.substringAfter('=')?.trim('"')
            require(version?.substringBefore('.') == "21") { "Developer H1 requires a full Java 21 JDK" }
            val script = stage.resolve("gradlew")
            require(Files.isRegularFile(script, NOFOLLOW_LINKS)) { "Missing ordinary POSIX project Gradle wrapper launcher" }
            val buildRoot = stage.resolve("build/libs")
            require(!Files.exists(buildRoot, NOFOLLOW_LINKS)) { "Unexpected pre-existing staged JAR output" }
            val report = stage.resolve(RECEIPT)
            val log = stage.resolve(LOG)
            require(!Files.exists(log.parent, NOFOLLOW_LINKS) || Files.isDirectory(log.parent, NOFOLLOW_LINKS)) {
                "Reserved evidence directory is not an ordinary directory"
            }
            require(!Files.exists(report, NOFOLLOW_LINKS) && !Files.exists(log, NOFOLLOW_LINKS)) {
                "Reserved developer evidence paths already exist"
            }
            for (edit in changes) if (edit.before != edit.after) Files.writeString(edit.file, edit.after)
            if (dependencies.carriesJSpecify) NeoBackportJSpecify.stage(stage)
            val javaFml = try {
                H1JavaFml.capture(stage,metadata)
            } catch (failure: Exception) {
                return Outcome("SOURCE_BLOCKED_NOT_BUILT", details + ("JavaFML source check failed: " +
                    failure.message.orEmpty().replace(Regex("""\p{C}"""), " ").take(320)))
            }
            Files.createDirectories(log.parent)
            val observation = H1JavaOrigin.observe(stage, workspace)
            observation.unavailable?.let { details += "Java producer observation unavailable: " + it }
            Files.createFile(log)
            val command = listOf("sh", "./gradlew", "--offline", "--no-daemon", "--console=plain",
                "-Dorg.gradle.java.home=" + java) + observation.arguments()
            val stdout = ProcessBuilder(command).directory(stage.toFile()).redirectErrorStream(true).redirectOutput(log.toFile())
            stdout.environment()["JAVA_HOME"] = java.toString()
            stdout.environment()["PATH"] = java.resolve("bin").toString() + File.pathSeparator + System.getenv("PATH").orEmpty()
            val process = stdout.start()
            active = process
            if (!process.waitFor(30, TimeUnit.MINUTES)) {
                stop(process)
                retain = true
                return Outcome("BUILD_TIMEOUT_NOT_BUILT", details + "Gradle did not finish within 30 minutes; inspect " + LOG, stage = stage)
            }
            if (process.exitValue() != 0) {
                retain = true
                return Outcome("BUILD_FAILED_NOT_BUILT", details + ("Gradle exit " + process.exitValue() + "; inspect " + LOG), stage = stage)
            }
            if (!Files.isDirectory(buildRoot, NOFOLLOW_LINKS)) {
                retain = true
                return Outcome("JAR_UNBOUND_NOT_BUILT", details + "Gradle completed without an ordinary build/libs directory", stage = stage)
            }
            val jars = Files.list(buildRoot).use { entries ->
                entries.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".jar") }.sorted().toList()
            }
            if (jars.size != 1) {
                retain = true
                return Outcome("JAR_UNBOUND_NOT_BUILT", details + "Gradle completed without exactly one NeoForge mod JAR at build/libs", stage = stage)
            }
            val jar = jars.single()
            val digest = sha256(jar)
            val linkage = try {
                H1JavaFml.artifact(jar,javaFml)
            } catch (failure: Exception) {
                retain = true
                return Outcome("JAR_UNBOUND_NOT_BUILT", details + ("JavaFML archive check failed: " +
                    failure.message.orEmpty().replace(Regex("""\p{C}"""), " ").take(320)),stage = stage)
            }
            val identity = try {
                observation.verify(jar, digest)
            } catch (failure: Exception) {
                retain = true
                return Outcome("JAR_UNBOUND_NOT_BUILT", details + linkage + "Gradle exit: 0" +
                    ("Java producer check failed: " +
                        failure.message.orEmpty().replace(Regex("""\p{C}"""), " ").take(320)), stage = stage)
            }
            if (dependencies.carriesJSpecify && !NeoBackportJSpecify.verified(jar)) {
                retain = true
                return Outcome("JAR_UNBOUND_NOT_BUILT", details +
                    "JSpecify runtime carrier, nested version or license does not match", stage = stage)
            }
            if (sha256(jar) != digest) {
                retain = true
                return Outcome("JAR_UNBOUND_NOT_BUILT", details + "JAR changed during archive checks", stage = stage)
            }
            val evidence = listOf(linkage, identity, "Build command: " + command.joinToString(" "), "Gradle exit: 0",
                "Candidate: " + stage.relativize(jar).invariantSeparatorsPathString + "; SHA-256 " + digest,
                "Gradle log: " + LOG + "; SHA-256 " + sha256(log), "Strict acceptance: NOT RUN")
            Files.writeString(report, Outcome("BUILT_NOT_STRICT", details + evidence).text(), CREATE_NEW)
            require(!Files.exists(out, NOFOLLOW_LINKS)) { "Output appeared while building; no candidate published" }
            // A fresh sibling makes atomic publication possible; do not fall back to a partial copy.
            Files.move(stage, out, ATOMIC_MOVE)
            return Outcome("BUILT_NOT_STRICT", details + evidence, output = out)
        } catch (err: Exception) {
            if (err is InterruptedException) Thread.currentThread().interrupt()
            active?.let { if (it.isAlive) stop(it) }
            return Outcome("DEV_EXECUTION_FAILED_NOT_BUILT", details + (err.message ?: err::class.java.simpleName))
        } finally {
            if (!retain && Files.exists(workspace, NOFOLLOW_LINKS)) {
                Files.walk(workspace).use { children -> children.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            }
        }
    }

    private fun sourceProfile(source: com.modporter.platforms.PlatformProfile, target: com.modporter.platforms.PlatformProfile) =
        listOf("Source platform: " + source.platform + " (" + source.loaderVersion + ", Gradle " + source.gradleVersion + ")",
            "Target platform: " + target.platform + " (" + target.loaderVersion + ", Gradle " + target.gradleVersion + ")")

    /** Bounded coverage, not a general Gradle or dynamic data-pack interpreter. */
    private fun inspectUnsupportedNativeScopes(
        root: Path, context: MigrationContext, pending: Set<Int>,
    ): com.modporter.core.pipeline.PassResult {
        val findings = mutableListOf<String>()
        val changes = mutableListOf<Change>()
        val builds = listOf("build.gradle", "build.gradle.kts").map(root::resolve).filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
        if (builds.size != 1) findings += "build: exactly one ordinary Gradle script must own this developer project"
        for (file in builds) {
            if (Files.size(file) > FILE_LIMIT) { findings += "build: declaration is beyond the bounded source model"; continue }
            val raw = Files.readString(file)
            val active = com.modporter.platforms.SourceMask.mask(raw)
            val values = com.modporter.platforms.SourceMask.mask(raw, literals = false)
            if (!Regex("""java\.toolchain\.languageVersion\s*=\s*JavaLanguageVersion\.of\(\s*25\s*\)""").containsMatchIn(active))
                findings += file.fileName.toString() + ": Java 25 entry needs an exact declaration before moving to Java 21"
            if (Regex("""\b(?:includeBuild|apply\s+from|buildscript|fileTree)\b""").containsMatchIn(active))
                findings += file.fileName.toString() + ": additional build logic needs a source-bound dependency and task model"
            values.lineSequence().withIndex().filter { (_, l) ->
                Regex("""\b(?:implementation|runtimeOnly|compileOnly|api|annotationProcessor|testImplementation|testRuntimeOnly|localRuntime)\b""")
                    .containsMatchIn(com.modporter.platforms.SourceMask.mask(l)) && l.contains(':')
            }.forEach { (i, l) ->
                // The bootstrap pass already reports this exact line as unresolved, never as admitted.
                if (file.fileName.toString() == "build.gradle" && i + 1 in pending) return@forEach
                findings += file.fileName.toString() + ":" + (i + 1) + ": dependency coordinate needs target equivalence: " + l.trim()
            }
        }
        val settingsFiles = listOf("settings.gradle", "settings.gradle.kts").map(root::resolve)
            .filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
        for (settings in settingsFiles) {
            if (Files.size(settings) > FILE_LIMIT || Regex("""\b(?:include|includeBuild|pluginManagement\s*\{[^}]*includeBuild)\b""")
                    .containsMatchIn(com.modporter.platforms.SourceMask.mask(Files.readString(settings)))) {
                findings += settings.fileName.toString() + ": additional Gradle modules need an explicitly bound output scope"
            }
        }
        val resourcesRoot = root.resolve("src")
        if (Files.isDirectory(resourcesRoot, NOFOLLOW_LINKS)) Files.walk(resourcesRoot).use { all ->
            all.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.forEach { file ->
                val name = file.fileName.toString()
                val rel = root.relativize(file).invariantSeparatorsPathString
                if (name.endsWith(".mixins.json") || name.endsWith(".refmap.json")) {
                    findings += rel + ": mixin target/descriptor ownership requires a target NeoForge proof"
                } else if (name == "pack.mcmeta" && rel != "src/main/resources/pack.mcmeta") {
                    findings += rel + ": second or nonstandard pack envelope needs source-set proof"
                } else if (Regex("^src/[^/]+/resources/assets/[^/]+/items/.+\\.json$").matches(rel)) {
                    findings += rel + ": newer client item model needs complete 1.21.1 carrier proof"
                }
            }
        }
        val path = root.resolve("src/main/resources/pack.mcmeta")
        if (Files.exists(path, NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > FILE_LIMIT) {
                findings += "src/main/resources/pack.mcmeta: unsupported pack metadata input"
            } else {
                val before = Files.readString(path)
                try {
                    val after = NeoBackportRecipeIngredients.packMetadata(before,
                        requireNotNull(context.source.resourcePackFormat), requireNotNull(context.source.resourcePackMinor),
                        requireNotNull(context.source.dataPackFormat), requireNotNull(context.source.dataPackMinor),
                        requireNotNull(context.target.resourcePackFormat), requireNotNull(context.target.dataPackFormat))
                    changes += Change(path, 1, "Use the native 1.21.1 pack format envelope", before, after,
                        Confidence.HIGH, "backport-standard-pack-envelope")
                } catch (err: Exception) {
                    findings += "src/main/resources/pack.mcmeta: " + (err.message ?: err::class.java.simpleName)
                }
            }
        }
        return com.modporter.core.pipeline.PassResult("H1 build/resource scope", changes, errors = findings)
    }

    private fun stop(active: Process) {
        active.descendants().forEach(ProcessHandle::destroyForcibly)
        active.destroyForcibly()
    }

    private fun sha256(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = stream.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
}

package com.modporter.backends.fabric

import com.modporter.routes.ProjectRouteInput
import com.modporter.routes.ProjectRouteProvider
import com.modporter.routes.MigrationContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.inputStream

/** Existing conservative source producer, bundled with the official CLI, not a runner. */
class FabricSourceRouteProvider : ProjectRouteProvider {
    override val id get() = "fabric-source"
    override fun run(context: MigrationContext, input: ProjectRouteInput): String {
        require(context.source.coordinate.loader == "fabric" && context.target.coordinate.loader == "fabric")
        require(!Files.isSymbolicLink(input.source)) { "Fabric input must not be a symlink" }
        require(input.dryRun || input.output != null) { "Fabric port needs an output directory" }
        val mapping = input.yarnClassPreflight
        val projection = input.qualifiedProjection
        val evidence = projection?.evidence
        require(evidence == null || !input.dryRun) { "Independent evidence is only for source output" }
        if (projection != null) {
            require(context.source.coordinate.minecraft == "1.20.1" && context.target.coordinate.minecraft == "1.21.1"
                && input.original == null && input.firstBuildHandoff == null && mapping == null) {
                "Qualified H1 projection cannot run on a different route or admit a built handoff"
            }
            require((projection.intent == null) == (projection.trustedIntentSha256 == null)
                && (input.dryRun || projection.intent != null)) { "A reviewed project intent and SHA-256 are required" }
        }
        require(mapping == null || (input.dryRun && input.original == null && input.firstBuildHandoff == null)) {
            "Yarn class preflight is only for a first-hop Fabric dry-run without build evidence"
        }
        val work = try {
            Files.createTempDirectory("modporter-fabric-provider-")
        } catch (e: IOException) {
            throw IllegalArgumentException("Fabric source provider needs a writable Java temporary directory", e)
        }
        try {
            val (entry, extra) = when {
                evidence != null -> "fabric_yarn_export.py" to projectionPayload + mappingPayload + yarnRules + yarnExport
                projection != null -> "fabric_h1_dispatch.py" to projectionPayload + mappingPayload + yarnRules
                mapping != null -> "fabric_yarn_route_preflight.py" to mappingPayload
                else -> "fabric_port.py" to emptyList()
            }
            for (name in payload + extra) {
                val resource = requireNotNull(javaClass.getResourceAsStream("/modporter/fabric-source/$name")) {
                    "Bundled Fabric source provider resource is missing: $name"
                }
                val file = work.resolve(name)
                file.parent.createDirectories()
                resource.use { Files.copy(it, file) }
            }
            val python = if (System.getProperty("os.name").lowercase(Locale.ROOT).startsWith("windows")) "python" else "python3"
            val stdout = work.resolve("stdout")
            val stderr = work.resolve("stderr")
            val command = mutableListOf(python, "-I", "-B", "-c",
                "import sys,runpy; from pathlib import Path; " +
                    "assert sys.version_info >= (3,11), 'Fabric needs Python 3.11 or newer'; p=sys.argv.pop(1); " +
                    "sys.argv[0]=p; sys.path.insert(0,str(Path(p).parent)); runpy.run_path(p,run_name='__main__')",
                work.resolve(entry).toString(),
                if (input.dryRun) "plan" else "port",
                "--src", input.source.toAbsolutePath().toString(),
                "--to", context.target.coordinate.minecraft,
                "--lock", input.sdkLock.toAbsolutePath().toString())
            mapping?.let { command += listOf("--mapping-input", it.toAbsolutePath().toString()) }
            projection?.let {
                command += listOf("--profile", it.profile.toAbsolutePath().toString(),
                    "--trusted-profile-sha256", it.trustedProfileSha256)
                if (it.intent != null) {
                    command += listOf("--intent", it.intent.toAbsolutePath().toString(),
                        "--trusted-intent-sha256", requireNotNull(it.trustedIntentSha256))
                }
            }
            evidence?.let {
                command += listOf("--projection", it.plan.toAbsolutePath().toString(),
                    "--toolchain", it.toolchain.toAbsolutePath().toString(),
                    "--receipt", it.receipt.toAbsolutePath().toString(),
                    "--trusted-receipt-sha256", it.trustedReceiptSha256)
            }
            input.original?.let { command += listOf("--original", it.toAbsolutePath().toString()) }
            input.firstBuildHandoff?.let {
                command += listOf(
                    "--require-h1-build",
                    "--first-jar", it.archive.toAbsolutePath().toString(),
                    "--first-build-receipt", it.receipt.toAbsolutePath().toString(),
                    "--trusted-first-build-receipt-sha256", it.trustedReceiptSha256,
                )
            }
            if (!input.dryRun) command += listOf("--out", input.output!!.toAbsolutePath().toString())
            val process = try {
                ProcessBuilder(command).directory(work.toFile())
                    .redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start()
            } catch (e: IOException) {
                throw IllegalArgumentException("Cannot start bundled Fabric source provider; install Python 3.11+ in PATH", e)
            }
            process.outputStream.close()
            try {
                require(process.waitFor(if (projection != null) 450 else 120, TimeUnit.SECONDS)) { "Fabric source provider timed out" }
            } finally {
                if (process.isAlive) {
                    if (projection != null) process.descendants().use { children ->
                        children.forEach { it.destroyForcibly() }
                    }
                    process.destroyForcibly()
                    process.waitFor(5, TimeUnit.SECONDS)
                }
            }
            val err = readTranscript(stderr)
            require(process.exitValue() == 0) { err.trim().ifEmpty { "Fabric source provider failed (exit ${process.exitValue()})" } }
            val result = readTranscript(stdout)
            require(result.isNotBlank()) { "Fabric source provider returned no receipt" }
            return result
        } catch (e: IOException) {
            throw IllegalArgumentException("Fabric source provider I/O failed: ${e.message}", e)
        } finally {
            work.toFile().deleteRecursively()
        }
    }

    private fun readTranscript(path: Path): String {
        val max = 1024 * 1024
        return path.inputStream().use { input ->
            val bytes = input.readNBytes(max + 1)
            require(bytes.size <= max) { "Fabric source provider transcript exceeded its limit" }
            bytes.toString(Charsets.UTF_8)
        }
    }

    companion object {
        private val payload = listOf(
            "fabric_port.py", "fabric/__init__.py", "fabric/artifact.py", "fabric/catalog.py", "fabric/effective.py", "fabric/route.py"
        )
        private val yarnRules = listOf(
            "fabric_h1_dispatch.py", "fabric/yarn_h1.py", "fabric/yarn_layout.py", "fabric_sdk_preflight.py",
            "fabric/yarn/YarnContract.java", "fabric/yarn/YarnPass.java", "fabric/yarn/PayloadPass.java",
            "fabric/yarn/FoodPass.java", "fabric/yarn/DebugPass.java", "fabric/yarn/PositionedPass.java",
            "fabric/yarn/AtlasPass.java", "fabric/yarn/AtlasBounds.java", "fabric/yarn/AtlasCells.java",
            "fabric/yarn/AtlasBridge.java.template"
        )
        private val yarnExport = listOf(
            "fabric_yarn_export.py", "fabric_yarn_independent.py", "fabric_independent_h1.py",
            "fabric/independent/IndependentH1.java", "fabric/independent/YarnNamedTable.java",
            "fabric/independent/YarnSelectors.java"
        )
        private val projectionPayload = listOf(
            "fabric_h1_projection.py", "fabric/qualified_h1.py", "fabric/qualified_layout.py",
            "fabric/qualified/StateContract.java", "fabric/qualified/StatePropertyRules.java",
            "fabric/qualified/LegacyIdentityStrategy.java", "fabric/qualified/RecordVariantRule.java",
            "fabric/qualified/ImmutableReferenceView.java.template"
        )
        private val mappingPayload = listOf("fabric_yarn_classes.py", "fabric_yarn_route_preflight.py")
    }
}

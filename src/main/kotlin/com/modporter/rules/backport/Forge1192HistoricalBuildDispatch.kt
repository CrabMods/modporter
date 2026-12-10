package com.modporter.rules.backport

import com.modporter.core.pipeline.*
import com.modporter.rules.backport.dependencies.HistoricalForgeOwner
import com.modporter.rules.backport.dependencies.JeiClientSourceTransport
import com.modporter.rules.backport.dependencies.JeiGradleSourceRoles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Atomically plan the reviewed legacy Groovy owner and optional JEI source dependency boundary. */
internal object Forge1192HistoricalBuildDispatch : ProjectScopedPass {
    override val name = "Forge 1.19.2 historical owner and typed optional JEI"
    override val order = 8
    override val migratesBuildRoot = true
    private const val RULE = "forge1192-historical-validated-file"
    private const val EVIDENCE = "MODPORTER_FORGE1192_REVIEWED_ARTIFACT_DIRECTORY"
    private data class Pending(val path: Path,val before: String,val after: String)

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    // Downstream dry-run planners see the same owned file state as apply, without changing anything.
    internal fun preview(path: Path, prior: List<PassResult>): String =
        prior.asSequence().flatMap { it.changes.asSequence() }.lastOrNull { it.ruleId == RULE && it.file == path }?.after
            ?: Files.readString(path)

    internal fun withReviewedArtifacts(root: Path, rootArtifacts: Path, apply: Boolean): PassResult = run(root, apply, rootArtifacts)

    private fun run(root: Path, apply: Boolean, rootArtifacts: Path? = null): PassResult {
        try {
            val owner = GradleModLayout.modModule(root)
            val build = owner.resolve("build.gradle")
            val props = owner.resolve("gradle.properties")
            if (!Files.isRegularFile(build, NOFOLLOW_LINKS) || !Files.isRegularFile(props, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
            val originalBuild = Files.readString(build)
            val originalProps = Files.readString(props)
            val historical = originalBuild.contains("net.neoforged.gradle") && originalBuild.contains("net.neoforged:forge:")
            val jei = JeiGradleSourceRoles.candidate(originalProps)
            if (!historical && !jei) return PassResult(name, emptyList())

            require(owner == root) { "Historical Groovy build ownership in multi-module layouts requires a reviewed settings binding" }
            val settings = root.resolve("settings.gradle")
            require(!historical || Files.isRegularFile(settings, NOFOLLOW_LINKS)) { "Historical source requires exact settings.gradle" }
            val originalSettings = if (historical) Files.readString(settings) else ""
            var planned = HistoricalForgeOwner.Inputs(originalBuild,originalSettings,originalProps)
            val notes = mutableListOf<ReportNote>()
            val edits = mutableListOf<Pending>()
            val dir = rootArtifacts ?: Path.of(requireNotNull(System.getenv(EVIDENCE)?.takeIf { it.isNotBlank() }) {
                "Resolve the reviewed historical dependency artifacts first ($EVIDENCE)"
            })
            require(Files.isDirectory(dir, NOFOLLOW_LINKS)) { "Reviewed dependency artifact directory is not a regular directory" }
            fun bytes(file: String, expected: String): ByteArray {
                val p = dir.resolve(file)
                require(Files.isRegularFile(p, NOFOLLOW_LINKS) && Files.size(p) in 1L..30_000_000L) {
                    "Missing reviewed dependency: $file"
                }
                val b=Files.readAllBytes(p)
                val sha = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b))
                require(sha == expected) { "Unexpected digest for reviewed dependency: $file" }
                return b
            }
            if (historical) {
                val authority = HistoricalForgeOwner.Authority.verified(
                    bytes("neoforge-userdev.jar","6fdc3208d60ccac4b16426dd2c167ed36a0d6e64f9db299618ecdd17c20ef30f"),
                    bytes("mcp-config.zip","f46d1050d8bed9046886b90a0d2fb80b4c6b5120fc35d32e5d37498dbe0a6d2a"),
                    bytes("sugarcane.zip","2e64343e0482b9edd8d6e8a828a851acb744422dbb07b47663afa78b6e2d3fa7"),
                    bytes("sugarcane.pom","b111051519d675b5e92827fe2c8b95cdc5a97ea6703ef4b60c6bcd62df21dcba"))
                val result = HistoricalForgeOwner.inspect(planned,authority)
                require(result.errors().isEmpty()) { result.errors().joinToString("; ") }
                planned=result.output()
                notes.addAll(result.decisions().map { ReportNote("Historical source build ownership",it) })
            }
            if (jei) {
                // Mod role is optional at consumer metadata; exact target ABI and its own runtime closure are proved independently.
                val old = bytes("jei-source-forge.jar","e3d8f2c4028fa431368d42bde25b92b2210bddd2e1fb59a932d0c2cc62dd3587")
                val next = bytes("jei-target-forge.jar","dc81ba6506182d27efc46727200458aa284bdaca60ff1dd4976b19d3e818f76a")
                bytes("jei-target-common-api.jar","9fcd511403b409cdfc8e842e3f62d66e4d4c3c6c9fe2f4284919b4ca9848ab61")
                bytes("jei-target-forge-api.jar","2fe9dcd7bbbf513f3122eb8b5f5fd3e901de7776a711ec7eb13b0645a2394597")
                bytes("mezz-config-forge.jar","cffdc93443ca82ab2d414958a24c766ae0b0dc1dc1e9fda943cb20005a8313d0")
                bytes("mezz-config-api.jar","b94a1427a320446be169cb698f232e71a959b964caecc36c38d2ff65c74bd666")
                val jroot=owner.resolve("src/main/java")
                require(Files.isDirectory(jroot,NOFOLLOW_LINKS)) { "JEI compatibility proof requires actual consumer Java sources" }
                val inputs=Files.walk(jroot).use { paths ->
                    paths.filter { Files.isRegularFile(it,NOFOLLOW_LINKS)&&it.toString().endsWith(".java") }.sorted().toList()
                        .associate { jroot.relativize(it).joinToString("/") to Files.readString(it) }
                }
                val render=JeiClientSourceTransport.inspect(inputs,old,next,true)
                require(render.errors().isEmpty()) { render.errors().joinToString("; ") }
                for ((path,content) in render.edits().toSortedMap()) edits+=Pending(jroot.resolve(path),inputs.getValue(path),content)
                // Pure stock Forge projects can enter this pass before property retargeting. Preview
                // is not silently guessed: only the established owner path is supported here.
                require(historical) { "Modern JEI version also requires the proved source-to-target Gradle ownership plan" }
                val values=JeiGradleSourceRoles.retarget(originalBuild,originalProps,planned.build(),planned.properties())
                planned=HistoricalForgeOwner.Inputs(planned.build(),planned.settings(),values)
                notes+=ReportNote("Optional JEI dependency","Proved native 15.20.0.106→11.81.0.1103: compile-only Common and Forge API, compile/dev-runtime Forge; conditional MezzConfig 0.7.1. Client is a separate gate.")
            }
            edits+=Pending(build,originalBuild,planned.build())
            if(historical)edits+=Pending(settings,originalSettings,planned.settings())
            edits+=Pending(props,originalProps,planned.properties())
            val changes=edits.filter { it.before!=it.after }
            if(apply)commit(changes)
            return PassResult(name,changes.map { Change(it.path,1,"Normalize reviewed historical source ownership",it.before,it.after,Confidence.HIGH,RULE) },notes=notes)
        } catch(e: IOException) {
            return PassResult(name,emptyList(),errors=listOf("Cannot verify historical build/JEI: ${e.message}"))
        } catch(e: RuntimeException) {
            return PassResult(name,emptyList(),errors=listOf("Cannot verify historical build/JEI: ${e.message}"))
        }
    }

    private fun commit(changes: List<Pending>){
        // All destinations are pre-existing source regular files in the CLI-owned output.
        val pending=mutableListOf<Pair<Path,Pending>>()
        val done=mutableListOf<Pending>()
        try {
            for (x in changes) {
                require(Files.isRegularFile(x.path,NOFOLLOW_LINKS)&&Files.readString(x.path)==x.before) {
                    "Source changed during historical owner preflight: ${x.path}"
                }
                val tmp=Files.createTempFile(x.path.parent,".modporter-historical-",".pending")
                pending+=tmp to x
                Files.writeString(tmp,x.after)
            }
            for ((tmp,x) in pending){
                Files.move(tmp,x.path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                done+=x
            }
        } catch(e: Exception) {
            for(x in done.asReversed()) {
                try {
                    if(Files.readString(x.path)==x.after) Files.writeString(x.path,x.before)
                } catch(rollback: Exception) { e.addSuppressed(rollback) }
            }
            throw e
        } finally { for((p,_) in pending) Files.deleteIfExists(p) }
    }
}

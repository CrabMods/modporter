package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.GradleModLayout
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Accepted 1.21.1 data generator outputs carried into the 26.1.2 port as static resources.
 *
 * A data generator statement that dereferences an optional integration without a NeoForge 26.1.2 build can never run
 * at 26.1.2: the integration is absent from the 26.1.2 dependency closure, so its classes cannot be on the classpath.
 * Neo2612OptionalIntegrations skips exactly those statements and attributes their outputs from the statement's
 * literal recipe id, verified against the accepted 1.21.1 output. The outputs keep their place in the data pack
 * under a dedicated root of the main source set, because NeoForge's data generator cache (HashCache#purgeStaleAndWrite)
 * deletes every file in its output directory that the current run did not produce.
 *
 * Each carried file keeps a `neoforge:conditions` entry `neoforge:mod_loaded` naming the integration. 26.1.2
 * SimpleJsonResourceReloadListener decodes data files through ConditionalOps#createConditionalCodec (key
 * `neoforge:conditions`), which returns empty without decoding the content when a condition fails, and
 * ModLoadedCondition (codec field `modid`, NeoForgeMod `mod_loaded`) is false whenever the mod is absent. The runtime
 * effect is therefore that of the accepted 1.21.1 output in every environment.
 */
class Neo2612CarriedOutputs {
    /** One carried file: [path] below the resource root, from the accepted [source] the [statement] produced. */
    class Output(val path: String, val source: Path, val sourceSha256: String, val recipe: String,
        val statement: String, val integration: String, val modIds: Set<String>)

    private val byProject = ConcurrentHashMap<Path, List<Output>>()

    fun record(project: Path, outputs: List<Output>) { byProject[key(project)] = outputs }
    fun outputs(project: Path): List<Output> = byProject[key(project)].orEmpty()
    private fun key(project: Path) = project.toAbsolutePath().normalize()

    companion object {
        /** The carried resource root, relative to the mod module; outside `src/generated`. */
        const val ROOT = "src/carried/resources"
        const val RULE = "neo2612-optional-integration-carried-output"

        /** The carried roots of a project (its root and its mod module). */
        fun roots(project: Path): List<Path> = listOf(project, GradleModLayout.modModule(project)).distinct().map { it.resolve(ROOT) }

        /** The build script with the carried root added to the main source set's resources (once). */
        fun wire(script: String, kotlinDsl: Boolean): String {
            if (script.contains(ROOT)) return script
            val statement = if (kotlinDsl) "the<SourceSetContainer>().named(\"main\") { resources.srcDir(\"$ROOT\") }"
                else "sourceSets.main.resources.srcDir('$ROOT')"
            val newline = if (script.contains("\r\n")) "\r\n" else "\n"
            return script.trimEnd() + newline + newline +
                "// ModPorter: accepted 1.21.1 data generator outputs whose statements need an optional integration without a$newline" +
                "// NeoForge 26.1.2 build (MODPORTER-PROVENANCE.json carriedDataOutputs); kept outside the datagen output directory.$newline" +
                statement + newline
        }
    }
}

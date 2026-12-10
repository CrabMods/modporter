package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/**
 * Explicit route-scoped selection via --route-rule-inputs <marker> (exactly seven lines):
 *   native-text-v1
 *   /physical/path/to/the/source/producer.jar
 *   /physical/path/to/the/target/producer.jar
 *   /physical/path/to/the/source/brigadier-1.0.17.jar
 *   /physical/path/to/the/target/brigadier-1.0.18.jar
 *   /physical/path/to/the/source/gson-2.8.0.jar
 *   /physical/path/to/the/target/gson-2.8.9.jar
 * Paths supply artifacts, never trust digests from the marker or neighboring files.
 */
internal class Forge1165NativeTooltipTextPass private constructor(private val marker: Path) : Pass {
    override val name = "Forge 1.16.5 to 1.18.2 native text opt-in"
    override val order = 40

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit)
    private data class Staged(val source: Source, val output: String, val changes: List<Change>)

    private fun process(project: Path, apply: Boolean): PassResult = try {
        require(Files.isRegularFile(marker, NOFOLLOW_LINKS) && marker.toRealPath() == marker) {
            "Opt-in marker must be a physical file"
        }
        val markerText = read(marker, 16384)
        val manifest = markerText.removeSuffix("\n").split('\n')
        require(manifest.size == 7 && manifest[0] == profile) {
            "Expected native-text-v1 marker and physical source/target SDK plus Brigadier and Gson paths"
        }
        val sdk = Forge1165To1182PinnedSdkPair.open(Path.of(manifest[1]), Path.of(manifest[2]))
        val textApi = Forge1165To1182PinnedSdkPair.TextAncestors.open(
            Path.of(manifest[3]), Path.of(manifest[4]), Path.of(manifest[5]), Path.of(manifest[6]))
        val src = project.toAbsolutePath().normalize().resolve("src/main/java")
        if (!Files.exists(src, NOFOLLOW_LINKS)) PassResult(name, emptyList()) else {
            require(Files.isDirectory(src, NOFOLLOW_LINKS) && src.toRealPath() == src) {
                "Source root must be physical"
            }
            val old = CombinedTypeSolver(sdk.sourceSolver(), *textApi.sourceSolvers(), ReflectionTypeSolver(true))
            val target = CombinedTypeSolver(sdk.targetSolver(), *textApi.targetSolvers(), ReflectionTypeSolver(true))
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            val attributed = CombinedTypeSolver(sdk.sourceSolver(), *textApi.sourceSolvers(), ReflectionTypeSolver(true), JavaParserTypeSolver(src, config))
            val parser = JavaParser(config.setSymbolResolver(JavaSymbolSolver(attributed)))
            val rule = Forge1165NativeTooltipTextRule(old, target)
            val cohort = mutableListOf<Source>()
            var total = 0L
            Files.walk(src).use { walk ->
                walk.sorted().forEach { f ->
                    require(!Files.isSymbolicLink(f)) { "Symbolic link in native text source cohort" }
                    if (Files.isRegularFile(f, NOFOLLOW_LINKS) && f.toString().endsWith(".java")) {
                        val raw = read(f, 2097152)
                        total += raw.length
                        require(total <= 8388608) { "Native text source cohort exceeds safe analysis size" }
                        val parsed = parser.parse(raw)
                        require(parsed.isSuccessful) { "Could not parse source cohort: " + src.relativize(f) }
                        cohort.add(Source(f, raw, parsed.result.orElseThrow()))
                    }
                }
            }

            val units = cohort.map { it.unit }
            require(rule.checkCohort(units)) { "Authored shadow in a protected native namespace" }
            val skipped = mutableListOf<String>()
            val outputs = cohort.mapNotNull { source ->
                val plan = rule.plan(source.text, source.unit, units)
                skipped += plan.skipped.map { "${src.relativize(source.path)}: $it" }
                if (plan.edits.isEmpty()) null else Staged(source, plan.output, listOf(
                    Change(source.path, 1, "Migrate closed native text expression (${plan.edits.size} edits)",
                        source.text, plan.output, Confidence.HIGH, "forge-native-closed-text-v1")
                ))
            }
            // Reject artifact / selection drift in both Plan and Apply. Inspect the whole source
            // cohort before writing because a protected shadow can appear in a different Java file.
            sdk.revalidate()
            textApi.revalidate()
            require(markerText == read(marker, 16384)) { "Native text opt-in changed during analysis" }
            verifyCohort(src, cohort)
            if (apply) for (change in outputs) {
                val file = change.source.path
                require(file.toRealPath() == file && read(file, 2097152) == change.source.text) {
                    "Preimage drift before native text edit"
                }
                Files.writeString(file, change.output, NOFOLLOW_LINKS,
                    java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)
            }
            PassResult(name, outputs.flatMap { it.changes }, skipped = skipped)
        }
    } catch (e: IllegalArgumentException) {
        PassResult(name, emptyList(), skipped = listOf(e.message ?: "Native text evidence rejected"))
    } catch (e: IOException) {
        PassResult(name, emptyList(), skipped = listOf("Native text evidence or source is not readable: ${e.javaClass.simpleName}"))
    }

    private fun verifyCohort(src: Path, sources: List<Source>) {
        val expected = sources.associateBy { it.path }
        var count = 0
        require(src.toRealPath() == src) { "Native text source root changed" }
        Files.walk(src).use { walk ->
            walk.forEach { f ->
                require(!Files.isSymbolicLink(f)) { "Symbolic link in native text source cohort" }
                if (Files.isRegularFile(f, NOFOLLOW_LINKS) && f.toString().endsWith(".java")) {
                    require(f.toRealPath() == f && expected[f]?.text == read(f, 2097152)) {
                        "Native text source cohort changed during analysis"
                    }
                    count++
                }
            }
        }
        require(count == sources.size) { "Native text source cohort lost original files" }
    }

    private fun read(path: Path, maximum: Int): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Not a regular native text input" }
        val bytes = Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { it.readNBytes(maximum + 1) }
        require(bytes.size <= maximum) { "Native text input exceeds analysis size" }
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }

    companion object {
        const val profile = "native-text-v1"

        fun optIn(marker: Path?): Forge1165NativeTooltipTextPass? =
            marker?.toAbsolutePath()?.normalize()?.let(::Forge1165NativeTooltipTextPass)
    }
}

package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Profile: tcon-lazy-material-v1, then six verified paths in order: target Forge named SDK,
 * published TConstruct and Mantle, and target javafmllanguage, eventbus and fmlloader.
 * Initial closed scope is one Java compilation unit; no external authored dependency graph
 * or descriptor read is silently assumed. The whole file is guarded before a single write.
 */
internal class Forge1182ExistingNativeMaterialPass private constructor(private val marker: Path) : Pass {
    override val name = "Forge 1.18.2 already-native TCon material traits opt-in"
    override val order = 41
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(projectDir: Path, apply: Boolean): PassResult = try {
        require(marker.toRealPath() == marker) { "Not a physical material profile manifest" }
        val manifest = read(marker, 16384)
        val lines = manifest.removeSuffix("\n").split('\n')
        require(lines.size == 7 && lines[0] == profile) { "Unexpected native material profile or dependency paths" }
        val locked = Forge1165To1182PinnedSdkPair.MaterialTarget.open(lines.drop(1).map { Path.of(it) })
        val root = projectDir.toAbsolutePath().normalize().resolve("src/main/java")
        val source = singleSource(root)
        val before = read(source, 1048576)
        val sdk = CombinedTypeSolver(*locked.solvers(), ReflectionTypeSolver(true))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(sdk)))
        fun parse(s: String): CompilationUnit? = parser.parse(s).let { if (it.isSuccessful) it.result.orElse(null) else null }
        val unit = requireNotNull(parse(before)) { "Could not parse the complete native material source unit" }
        val result = TConExistingNativeMaterialRule(sdk).plan(before, unit, ::parse)
        if (result == null) skipped("No closed already-native TCon material trait cohort")
        else {
            locked.revalidate()
            require(manifest == read(marker, 16384) && singleSource(root) == source &&
                before == read(source, 1048576)) { "Native material profile or source preimage drift" }
            if (result.sites == 0) PassResult(name, emptyList()) else {
                if (apply) replace(source, before, result.text)
                PassResult(name, listOf(Change(source, 1, "Use an existing static trait handle without loading it (${result.sites} sites)",
                    before, result.text, Confidence.HIGH, "forge-native-tcon-material-id-only-v1")))
            }
        }
    } catch (e: IllegalArgumentException) {
        skipped(e.message ?: "Native material evidence not established")
    } catch (e: IOException) {
        skipped("Native material evidence or source not readable: ${e.javaClass.simpleName}")
    }

    private fun replace(source: Path, before: String, after: String) {
        val temp = Files.createTempFile(source.parent, ".material-traits-", ".java.tmp")
        try {
            Files.writeString(temp, after, NOFOLLOW_LINKS, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            val posix = Files.getFileAttributeView(source, java.nio.file.attribute.PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            if (posix != null) Files.setPosixFilePermissions(temp, posix.readAttributes().permissions())
            require(source.toRealPath() == source && read(source, 1048576) == before) { "Native material preimage drift before replace" }
            Files.move(temp, source, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun skipped(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    private fun singleSource(root: Path): Path {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Not a physical material source root" }
        val files = Files.walk(root).use { paths ->
            paths.peek { require(!Files.isSymbolicLink(it)) { "Symbolic link in material source cohort" } }
                .filter { it.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS) }.limit(2).toList()
        }
        require(files.size == 1 && files.single().toRealPath() == files.single()) {
            "Native material profile needs one completely attributed Java source unit"
        }
        return files.single()
    }

    private fun read(path: Path, max: Int): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Not a regular native material input" }
        val bytes = Files.newInputStream(path, StandardOpenOption.READ, NOFOLLOW_LINKS).use { it.readNBytes(max+1) }
        require(bytes.size <= max) { "Native material input exceeds scope limit" }
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }

    companion object {
        const val profile = "tcon-lazy-material-v1"
        fun optIn(marker: Path?): Forge1182ExistingNativeMaterialPass? =
            marker?.toAbsolutePath()?.normalize()?.let(::Forge1182ExistingNativeMaterialPass)
    }
}

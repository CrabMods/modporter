package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Project external source solver inputs only. Never copies them into migration output. */
internal data class PinnedSourceRoots(val root: Path, val expected: String) {
    fun verify() {
        require(treeSha(root) == expected) { "External Java source tree SHA-256 mismatch: $root" }
    }

    companion object {
        fun read(manifest: String?): List<PinnedSourceRoots> {
            if (manifest == null) return emptyList()
            require(manifest.isNotBlank()) { "Empty source dependency manifest path" }
            val file = Path.of(manifest).toRealPath()
            require(Files.isRegularFile(file) && Files.size(file) <= 32_768L) { "Invalid external Java source manifest" }
            val lines = Files.readAllLines(file, UTF_8).filter { it.isNotBlank() && !it.startsWith("#") }
            require(lines.isNotEmpty() && lines.size <= 16) { "Expected one to sixteen pinned external source roots" }
            val pins = lines.map { line ->
                val fields = line.split('\t')
                require(fields.size == 2 && fields[0].matches(Regex("[0-9a-f]{64}"))) { "Expected SHA-256<TAB>absolute Java source root" }
                val path = Path.of(fields[1])
                require(path.isAbsolute) { "External source root must be absolute" }
                val root = path.toRealPath()
                require(Files.isDirectory(root)) { "Missing external Java source root: $root" }
                PinnedSourceRoots(root, fields[0])
            }
            require(pins.map { it.root }.distinct().size == pins.size) { "Repeated dependency source root" }
            return pins.onEach { it.verify() }
        }

        // javac compiles a declared package regardless of the source's directory. Jar-first
        // symbol resolution is unsound if a pinned project declares an owner in either tree.
        private val possibleNativePackage = Regex("""package\s*(?:/|net\s*(?:/|\.\s*(?:/|minecraft)))""")
        private val nativePackages = listOf("net.minecraft", "net.minecraftforge")

        private fun verifyPackage(parser: JavaParser, bytes: ByteArray, relative: String) {
            val source = bytes.decodeToString(throwOnInvalidSequence = true)
            // Only a negative prefilter: separators can be comments, and unicode escapes are
            // processed before comments or tokens. Never decide ownership from matched text.
            if (!possibleNativePackage.containsMatchIn(source) &&
                !Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source) &&
                source.codePoints().noneMatch(Character::isIdentifierIgnorable)) return
            val parsed = parser.parse(source)
            require(parsed.isSuccessful && parsed.result.isPresent) {
                "Cannot establish the declared package of an external dependency: $relative"
            }
            val name = parsed.result.get().packageDeclaration.orElse(null)?.nameAsString ?: return
            val declared = name.codePoints().filter { !Character.isIdentifierIgnorable(it) }.toArray()
                .let { String(it, 0, it.size) }
            require(nativePackages.none { declared == it || declared.startsWith("$it.") }) {
                "An external dependency must not shadow authenticated native owners: $relative declares $declared"
            }
        }

        internal fun treeSha(root: Path): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val hex = HexFormat.of()
            val parser = JavaParser(ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
                .setPreprocessUnicodeEscapes(true)
                .setStoreTokens(false))
            val files = Files.walk(root).use { paths ->
                paths.filter {
                    require(!Files.isSymbolicLink(it)) { "Linked dependency source path: $it" }
                    it.fileName.toString().endsWith(".java")
                }.toList()
            }.map { path ->
                path to root.relativize(path).joinToString("/") { it.toString() }
            }.sortedBy { it.second }
            require(files.isNotEmpty()) { "No Java in external source root $root" }
            for ((file, relative) in files) {
                require(Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Non-regular dependency Java source: $file" }
                require('\t' !in relative && '\n' !in relative && '\r' !in relative) { "Invalid dependency Java path" }
                require(!relative.startsWith("net/minecraft/") && !relative.startsWith("net/minecraftforge/")) {
                    "An external dependency must not shadow authenticated native owners: $relative"
                }
                val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readBytes() }
                verifyPackage(parser, bytes, relative)
                val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                digest.update(("$relative\t${hex.formatHex(sha)}\n").toByteArray(UTF_8))
            }
            return hex.formatHex(digest.digest())
        }
    }
}

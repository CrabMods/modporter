package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Minecraft 26.1.2 supplies org.jspecify:jspecify:1.0.0 in all four client/server,
 * compile/runtime variants. 1.21.1 does not. All four annotations have RUNTIME
 * retention: neither deleting an annotation nor a compileOnly edge is equivalent.
 * Carry the unmodified library via the target loader's native, versioned Jar-in-Jar
 * support. This is not evidence of dependency resolution or of a successful launch.
 */
internal object NeoBackportJSpecify {
    private const val PACKAGE = "org.jspecify.annotations"
    private val types = setOf("NonNull", "Nullable", "NullMarked", "NullUnmarked")
    private const val NESTED = "META-INF/jarjar/jspecify-1.0.0.jar"
    private const val METADATA = "META-INF/jarjar/metadata.json"
    private const val LICENSE = "META-INF/modporter/jspecify-1.0.0/Apache-2.0.txt"
    private const val EXPECTED = "1fad6e6be7557781e4d33729d49ae1cdc8fdda6fe477bb0cc68ce351eafdfbab"
    private const val MAX_TEXT = 1_048_576L
    private val library = """
            implementation(jarJar("org.jspecify:jspecify:1.0.0") {
                version { strictly("[1.0.0]"); prefer("1.0.0") }
            })
    """.trimIndent().prependIndent("    ")
    private val license: ByteArray by lazy {
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge2612to1211/Apache-2.0.txt"))
            .use { it.readBytes() }.also { require(it.isNotEmpty()) }
    }

    private enum class Use { ABSENT, OWNED, UNKNOWN }

    // No text replacement. Parse actual annotation nodes and their imports, never
    // comments, strings, an annotation with the same simple name or a file name.
    private fun inspect(root: Path, preview: Boolean): Use {
        val src = root.resolve("src")
        if (!Files.exists(src, NOFOLLOW_LINKS)) return Use.ABSENT
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        var owned = false
        var unsafe = false
        var mentioned = false
        var count = 0
        var total = 0L
        Files.walk(src).use { files ->
            for (file in files.iterator()) {
                if (++count > 32_768 || Files.isSymbolicLink(file)) return Use.UNKNOWN
                if (Files.isDirectory(file, NOFOLLOW_LINKS)) continue
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return Use.UNKNOWN
                val name = src.relativize(file).invariantSeparatorsPathString
                if (name.endsWith(".jar", true) || name.endsWith(".class", true) ||
                    name.contains("/META-INF/jarjar/", true) || name.endsWith("/$LICENSE", true) ||
                    name.endsWith("/module-info.java") || name.endsWith(".kt") || name.endsWith(".groovy")) unsafe = true
                if (!name.endsWith(".java")) continue
                total += Files.size(file)
                if (total > 64 * MAX_TEXT || Files.size(file) > MAX_TEXT) return Use.UNKNOWN
                val text = Files.readString(file)
                val active = SourceMask.mask(text)
                if ("\\u" in text) unsafe = true
                if ("jspecify" !in active && !Regex("""\b(?:class|interface|record|enum)\s+org\b""").containsMatchIn(active)) continue
                val unit = parser.parse(text).takeIf { it.isSuccessful }?.result?.orElse(null) ?: return Use.UNKNOWN
                val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                if (pkg == "org.jspecify" || pkg.startsWith("org.jspecify.") ||
                    unit.types.any { it.nameAsString == "jspecify" && pkg == "org" }) unsafe = true
                val localNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                if ("org" in localNames || unit.imports.any { it.name.identifier == "org" }) unsafe = true
                // Inherited member types can shadow simple imports or the leading
                // package component. External graphs remain unresolved previews.
                if (!preview && (unit.imports.any { it.isAsterisk || it.isStatic } ||
                    unit.findAll(ClassOrInterfaceDeclaration::class.java).any { it.extendedTypes.isNotEmpty() ||
                        it.implementedTypes.isNotEmpty() } ||
                    unit.findAll(RecordDeclaration::class.java).any { it.implementedTypes.isNotEmpty() } ||
                    unit.findAll(EnumDeclaration::class.java).any { it.implementedTypes.isNotEmpty() } ||
                    unit.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any {
                        it.anonymousClassBody.isPresent })) unsafe = true
                val declared = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString.substringBeforeLast('.') == PACKAGE }
                if (unit.imports.any { it.nameAsString == PACKAGE && it.isAsterisk ||
                        it.isStatic && it.nameAsString.startsWith("$PACKAGE.") } ||
                    unit.imports.filter { !it.isAsterisk }.groupingBy { it.name.identifier }.eachCount().any { it.value > 1 } ||
                    declared.any { it.name.identifier !in types || it.name.identifier in localNames }) {
                    mentioned = true
                    unsafe = true
                }
                for (annotation in unit.findAll(AnnotationExpr::class.java)) {
                    val n = annotation.nameAsString
                    if (!n.startsWith("$PACKAGE.") && declared.none { it.name.identifier == n }) continue
                    mentioned = true
                    if (!name.startsWith("main/java/") || n.substringAfterLast('.') !in types ||
                        n.contains('.') && n.substringBeforeLast('.') != PACKAGE ||
                        annotation !is MarkerAnnotationExpr && !(annotation is NormalAnnotationExpr && annotation.pairs.isEmpty()))
                        unsafe = true
                    else owned = true
                }
            }
        }
        return when {
            !mentioned -> Use.ABSENT
            owned && !unsafe -> Use.OWNED
            else -> Use.UNKNOWN
        }
    }

    data class Plan(val used: Boolean, val pendingReason: String? = null)

    fun detect(root: Path): Plan = when (inspect(root, preview = true)) {
        Use.ABSENT -> Plan(used = false)
        Use.OWNED -> Plan(used = true)
        Use.UNKNOWN -> Plan(used = false, pendingReason = "ambiguous org.jspecify annotation owner, source scope, or existing jarjar carrier")
    }

    fun addDependency(script: String): String {
        if ("org.jspecify:jspecify" in SourceMask.mask(script, literals = false)) return script
        val nl = if ("\r\n" in script) "\r\n" else "\n"
        val insert = library.replace("\n", nl) + nl
        val depsMatch = Regex("""(?m)^[ \t]*dependencies[ \t]*\{""").find(script)
        if (depsMatch != null) {
            var depth = 0
            var closeIdx = -1
            for (i in depsMatch.range.last until script.length) {
                when (script[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) { closeIdx = i; break }
                    }
                }
            }
            if (closeIdx > 0) {
                val prefix = if (script[closeIdx - 1] == '\n') "" else nl
                return script.substring(0, closeIdx) + prefix + insert + script.substring(closeIdx)
            }
        }
        return script.trimEnd('\r', '\n') + nl + nl + "dependencies {" + nl + insert + "}" + nl
    }

    fun stage(root: Path, staging: NeoBackportStagingBuffer? = null) {
        val target = root.resolve("src/main/resources").resolve(LICENSE)
        if (staging != null) {
            if (!Files.exists(target, NOFOLLOW_LINKS)) {
                staging.stageBinaryWrite(target, license, allowOverwrite = false)
            }
            return
        }
        var parent = root
        for (component in Path.of("src/main/resources").resolve(LICENSE).parent) {
            parent = parent.resolve(component)
            if (!Files.exists(parent, NOFOLLOW_LINKS)) Files.createDirectory(parent)
            require(Files.isDirectory(parent, NOFOLLOW_LINKS)) { "JSpecify license path is not an ordinary directory" }
        }
        if (!Files.exists(target, NOFOLLOW_LINKS)) {
            Files.write(target, license, CREATE_NEW)
        }
    }

    // Match the pinned MDG writer's single-entry metadata, including range and
    // obfuscation, without accepting duplicate JSON keys or a path substitution.
    private const val ENTRY = """{"jars":[{"identifier":{"group":"org.jspecify","artifact":"jspecify"},"version":{"range":"[1.0.0]","artifactVersion":"1.0.0"},"path":"$NESTED","isObfuscated":false}]}"""
    // Compare the exact MDG token stream. Only skip JSON whitespace *between*
    // tokens: replacing whitespace globally would also accept "f a l s e".
    private val entryTokens = Regex(""""[^"]*"|false|.""").findAll(ENTRY).map { it.value }.toList()

    internal fun metadataMatches(text: String): Boolean {
        var i = 0
        fun spaces() {
            while (i < text.length && text[i] in " \r\n\t") i++
        }
        for (token in entryTokens) {
            spaces()
            if (!text.startsWith(token, i)) return false
            i += token.length
        }
        spaces()
        return i == text.length
    }

    // An entry can have an implicit directory even if no directory was
    // written. Reserve only the exact three payloads and their parent paths;
    // unrelated authors' files in adjacent directories remain legal.
    private val leaves = setOf(NESTED, METADATA, LICENSE)
    private val parents = leaves.flatMap { leaf ->
        generateSequence(leaf.substringBeforeLast('/')) { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }
    }.toSet()

    internal fun carrierLayout(names: List<String>): Boolean {
        if (names.size > 65_536 || names.distinct().size != names.size || !names.containsAll(leaves)) return false
        for (name in names) {
            if (name.length !in 1..1024 || name.startsWith('/') || '\\' in name || ':' in name ||
                name.any(Char::isISOControl) || name.removeSuffix("/").split('/').any { it.isEmpty() || it == "." || it == ".." } ||
                name.startsWith("META-INF/versions/", true) && name.endsWith(".class", true) ||
                name.startsWith("org/jspecify/", true) || name.endsWith(".jar", true) && name != NESTED) return false
            for (leaf in leaves) {
                if (name.equals(leaf, true) && name != leaf || name.startsWith("$leaf/", true)) return false
            }
            for (dir in parents) {
                if (name.equals(dir, true) || name.equals("$dir/", true) && name != "$dir/") return false
            }
        }
        return true
    }

    fun verified(path: Path): Boolean = try {
        JarFile(path.toFile()).use { jar ->
            val names = jar.entries().asSequence().take(65_537).map { it.name }.toList()
            require(carrierLayout(names))
            fun bytes(key: String): ByteArray {
                val entry = requireNotNull(jar.getJarEntry(key))
                require(entry.name == key && !entry.isDirectory && entry.size in 1..65_536L)
                return jar.getInputStream(entry).use { it.readNBytes(65_537) }.also { data ->
                    require(data.size.toLong() == entry.size && java.util.zip.CRC32().apply { update(data) }.value == entry.crc)
                }
            }
            val text = bytes(METADATA).decodeToString(throwOnInvalidSequence = true)
            metadataMatches(text) &&
                bytes(LICENSE).contentEquals(license) &&
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(NESTED))) == EXPECTED
        }
    } catch (_: Exception) { false }
}

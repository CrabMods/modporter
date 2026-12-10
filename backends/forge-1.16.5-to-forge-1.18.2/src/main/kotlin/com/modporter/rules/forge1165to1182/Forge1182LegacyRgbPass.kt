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

/** Explicit source-only fixed RGB profile for a closed already-native supplier cohort. */
internal class Forge1182LegacyRgbPass private constructor(private val marker: Path) : Pass {
    override val name = "Forge 1.18.2 pinned TCon fixed RGB and native material traits opt-in"
    override val order = 42
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(projectDir: Path, apply: Boolean): PassResult = try {
        val manifest = read(marker, 16384)
        val args = manifest.removeSuffix("\n").split('\n')
        require(args.size == 9 && args[0] == profile) { "Unexpected RGB profile or dependency paths" }
        val paths = args.drop(1).map(Path::of)
        val pair = Forge1165To1182PinnedSdkPair.open(paths[0], paths[2])
        val legacy = Forge1165To1182PinnedSdkPair.LegacyRgbSource.open(paths[1])
        val native = Forge1165To1182PinnedSdkPair.MaterialTarget.open(paths.drop(2))
        val root = projectDir.toAbsolutePath().normalize()
        val src = root.resolve("src/main/java")
        val source = singleSource(src)
        val before = read(source, 1048576)
        val packaged = Forge1182LegacyRgbPackage.open(root.resolve("src/main/resources"))
        val old = CombinedTypeSolver(pair.sourceSolver(), legacy.solver(), ReflectionTypeSolver(true))
        val target = CombinedTypeSolver(*native.solvers(),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver(packaged.archive), ReflectionTypeSolver(true))
        fun parser(solver: CombinedTypeSolver) =
            JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(solver)))
        fun parse(p: JavaParser, s: String): CompilationUnit? =
            p.parse(s).let { if (it.isSuccessful) it.result.orElse(null) else null }
        val original = requireNotNull(parse(parser(old), before)) { "Could not parse the complete old RGB source unit" }
        val tp = parser(target)
        val targetBefore = requireNotNull(parse(tp, before)) { "Could not parse the complete target RGB source unit" }
        val sites = TConLegacyRgbConstructorSite(old, target).analyze(before, original)
        val registration = TConAtomicStaticTraitRegistration(target, target)
        val bindings = registration.existingNativeBindings(targetBefore)
        if (original.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)
                .none { !it.isThis && it.arguments.size == 1 }) {
            PassResult(name, emptyList())
        } else if (sites.isEmpty() || bindings == null || sites.map { it.className }.toSet() != bindings.map { it.supplierType }.toSet()) {
            skipped("No closed fixed RGB suppliers for the existing native registry")
        } else {
            val edited = StringBuilder(before)
            sites.sortedByDescending { it.start }.forEach {
                require(edited.substring(it.start, it.end) == it.expected) { "RGB constructor preimage drift" }
                edited.replace(it.start, it.end, it.replacement)
            }
            val staged = edited.toString()
            val stagedTree = requireNotNull(parse(tp, staged)) { "Unable to reparse staged RGB source" }
            val traits = requireNotNull(TConExistingNativeMaterialRule(target).plan(staged, stagedTree) { parse(tp, it) }) {
                "No closed ID-only native material call cohort"
            }
            val after = requireNotNull(parse(tp, traits.text)) { "Invalid staged RGB material source" }
            require(registration.existingNativeBindings(after) == bindings && actualBridgeCalls(after, sites.size)) {
                "Staged RGB bridge, native registry or supplier identity changed"
            }
            pair.revalidate()
            legacy.revalidate()
            native.revalidate()
            packaged.revalidate()
            require(manifest == read(marker, 16384) && singleSource(src) == source && before == read(source, 1048576)) {
                "RGB profile or source preimage drift"
            }
            if (apply) replace(source, before, traits.text) { packaged.revalidate() }
            PassResult(name, listOf(Change(source, 1,
                "Preserve fixed RGB on authenticated native suppliers and keep native material traits ID-only",
                before, traits.text, Confidence.HIGH, "forge-native-tcon-fixed-rgb-v1")))
        }
    } catch (e: IOException) {
        skipped("RGB source or packaging evidence not readable: ${e.javaClass.simpleName}")
    } catch (e: RuntimeException) {
        skipped(e.message ?: "Could not establish pinned native RGB source scope")
    }

    private fun actualBridgeCalls(unit: CompilationUnit, n: Int): Boolean {
        val calls = unit.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).filter {
            it.nameAsString == "bind" &&
                it.scope.map { s -> s.toString() }.orElse("") == "com.modporter.runtime.forge1182.tcon.LegacyModifierRgb"
        }
        return calls.size == n && calls.all { c ->
            val method = c.resolve()
            method.toAst().isEmpty && method.isStatic &&
                method.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PUBLIC &&
                method.declaringType().qualifiedName == "com.modporter.runtime.forge1182.tcon.LegacyModifierRgb" &&
                method.numberOfParams == 2 && method.getParam(0).type.describe() == "slimeknights.tconstruct.library.modifiers.Modifier" &&
                method.getParam(1).type.describe() == "int" && method.returnType.isVoid
        }
    }

    private fun replace(source: Path, before: String, after: String, revalidate: () -> Unit) {
        val temp = Files.createTempFile(source.parent, ".RGB-traits-", ".java.tmp")
        try {
            Files.writeString(temp, after, NOFOLLOW_LINKS, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            val posix = Files.getFileAttributeView(source, java.nio.file.attribute.PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            if (posix != null) Files.setPosixFilePermissions(temp, posix.readAttributes().permissions())
            revalidate()
            require(source.toRealPath() == source && read(source, 1048576) == before) { "Native RGB preimage drift before replace" }
            Files.move(temp, source, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun skipped(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    private fun singleSource(root: Path): Path {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Not a physical RGB source root" }
        val files = Files.walk(root.parent.parent).use { paths ->
            paths.peek { require(!Files.isSymbolicLink(it)) { "Symbolic link in RGB source cohort" } }
                .filter { it.fileName.toString().substringAfterLast('.', "") in setOf("java", "kt", "groovy", "scala") &&
                    Files.isRegularFile(it, NOFOLLOW_LINKS) }.limit(2).toList()
        }
        require(files.size == 1 && files.single().startsWith(root) && files.single().toString().endsWith(".java") &&
            files.single().toRealPath() == files.single()) {
            "Native RGB profile needs one completely attributed Java source unit"
        }
        return files.single()
    }

    private fun read(path: Path, max: Int): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) { "Not a regular native RGB input" }
        val bytes = Files.newInputStream(path, StandardOpenOption.READ, NOFOLLOW_LINKS).use { it.readNBytes(max+1) }
        require(bytes.size <= max) { "Native RGB input exceeds scope limit" }
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }

    companion object {
        const val profile = "tcon-fixed-rgb-native-v1"
        fun optIn(marker: Path?): Forge1182LegacyRgbPass? =
            marker?.toAbsolutePath()?.normalize()?.let(::Forge1182LegacyRgbPass)
    }
}

package com.modporter.rules.forge1165to1182

import com.github.javaparser.ast.AccessSpecifier
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Static packed-coordinate arithmetic only; no outside-world receiver or engine behavior is inferred. */
internal class Forge1165PackedLightKeyPass private constructor(private val marker: Path) : Pass {
    override val name = "Forge native packed light-cache keys opt-in"
    // Attribute the untouched original before other Java passes introduce target-only types.
    override val order = 0
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class Edit(val start: Int, val end: Int, val from: String, val to: String)
    private data class Output(val source: Path, val before: String, val after: String, val count: Int)
    private class Input(val path: Path, val raw: String) : SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
        override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = raw
    }

    private fun process(projectDir: Path, apply: Boolean): PassResult = try {
        val manifest = read(marker, 16384)
        val lines = manifest.removeSuffix("\n").split('\n')
        require(lines.size in 3..4 && lines[0] == profile) { "Packed-key profile requires physical old/new named SDK paths" }
        val old = Path.of(lines[1])
        val pair = Forge1165To1182PinnedSdkPair.open(old, Path.of(lines[2]))
        val support = lines.getOrNull(3)?.let { Forge1165To1182PinnedSdkPair.PackedKeySupport.open(Path.of(it)) }
        val target = pair.targetSolver().solveType(targetOwner)
        require(target.declaredMethods.count {
            it.name == "asLong" && it.isStatic && it.accessSpecifier() == AccessSpecifier.PUBLIC &&
                it.toAst().isEmpty && it.toDescriptor() == "(III)J"
        } == 1) { "Missing the exact target static packed key ABI" }
        val src = projectDir.toAbsolutePath().normalize().resolve("src/main/java")
        val all = snapshot(src)
        val plan = if (all.values.none { Regex("\\bpack\\s*[(]").containsMatchIn(it) && it.contains(oldOwner) }) null else
            inspect(all, listOfNotNull(old, support?.file))
        pair.revalidate()
        support?.revalidate()
        require(manifest == read(marker, 16384) && all == snapshot(src)) { "Packed-key attribution preimage drift" }
        if (plan == null) PassResult(name, emptyList()) else {
            if (apply) replace(plan.source, plan.before, plan.after)
            PassResult(name, listOf(Change(plan.source, 1,
                "Migrate ${plan.count} exact type-qualified static packed-coordinate calls",
                plan.before, plan.after, Confidence.HIGH, "forge-packed-light-key-v1")))
        }
    } catch (e: IOException) {
        hold("Packed-key evidence unreadable: ${e.javaClass.simpleName}")
    } catch (e: RuntimeException) {
        hold(e.message ?: "Could not attribute the packed-key source cohort")
    }

    private fun snapshot(root: Path): Map<Path, String> {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Expected physical Java source root" }
        var total = 0
        val files = linkedMapOf<Path, String>()
        Files.walk(root.parent.parent).use { paths ->
            paths.sorted().forEach { f ->
                require(!Files.isSymbolicLink(f)) { "Symbolic link in packed-key source cohort" }
                val ext = f.fileName.toString().substringAfterLast('.', "")
                if (Files.isRegularFile(f, NOFOLLOW_LINKS) && ext in setOf("java", "kt", "scala", "groovy")) {
                    require(ext == "java" && f.startsWith(root)) { "Untracked code source root in packed-key profile" }
                    val s = read(f, 1048576)
                    total += s.length
                    require(files.size < 256 && total <= 8388608) { "Packed-key source cohort exceeds limits" }
                    files[f] = s
                }
            }
        }
        return files
    }

    private fun inspect(files: Map<Path, String>, classpath: List<Path>): Output? {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Packed-key attribution requires JDK 17 javac" }
        val diagnostic = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostic, null, Charsets.UTF_8).use { manager ->
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath)
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val task = compiler.getTask(null, manager, diagnostic, listOf("-proc:none", "--release", "17"),
                null, files.map { (p, raw) -> Input(p, raw) }) as JavacTask
            val units = task.parse().toList()
            task.analyze().toList()
            require(diagnostic.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) {
                "Cannot prove complete original javac attribution; packed-key writes withheld"
            }
            val trees = Trees.instance(task)
            val pos = trees.sourcePositions
            val sourceOwner = requireNotNull(task.elements.getTypeElement(oldOwner))
            val out = mutableListOf<Output>()
            for (u in units) {
                val pkg = u.packageName?.toString().orEmpty()
                require(listOf("net.minecraft", "net.minecraftforge").none { pkg == it || pkg.startsWith("$it.") }) {
                    "Authored source shadows a protected stock Java package"
                }
                val imported = u.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == oldOwner } ?: continue
                val f = Path.of(u.sourceFile.toUri())
                val raw = files.getValue(f)
                val sites = mutableListOf<Edit>()
                val qualifiers = mutableSetOf<Long>()
                val identifiers = mutableSetOf<Long>()
                var nonMatchingOwner = false
                val inspect = object : TreePathScanner<Unit, Unit>() {
                    override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                        if (node.name.contentEquals("BlockPos")) identifiers += pos.getStartPosition(u, node)
                        super.visitIdentifier(node, unused)
                    }

                    override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                        val select = node.methodSelect as? MemberSelectTree
                        if (select != null && select.identifier.contentEquals("pack") && select.expression is IdentifierTree &&
                            (select.expression as IdentifierTree).name.contentEquals("BlockPos")) {
                            val sp = TreePath(currentPath, select)
                            val receiver = trees.getElement(TreePath(sp, select.expression))
                            val method = trees.getElement(sp) as? ExecutableElement
                            if (receiver !is TypeElement || receiver != sourceOwner || method == null || method.enclosingElement != sourceOwner ||
                                !method.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC)) ||
                                method.parameters.map { it.asType().kind } != listOf(TypeKind.INT, TypeKind.INT, TypeKind.INT) ||
                                method.returnType.kind != TypeKind.LONG || node.typeArguments.isNotEmpty()) {
                                nonMatchingOwner = true
                            } else {
                                qualifiers += pos.getStartPosition(u, select.expression)
                                val end = pos.getEndPosition(u, select).toInt()
                                sites += edit(raw, end - 4, end, "pack", "asLong")
                            }
                        }
                        super.visitMethodInvocation(node, unused)
                    }
                }
                inspect.scan(u, Unit)
                require(!nonMatchingOwner) { "Packed-key receiver is a value or does not resolve to the exact native type" }
                if (sites.isEmpty()) continue
                require(identifiers == qualifiers && u.imports.none {
                    it.isStatic && it.qualifiedIdentifier.toString().startsWith("$oldOwner.")
                }) { "Other BlockPos uses require an independent migration before this import may move" }
                val imp = imported.qualifiedIdentifier
                sites += edit(raw, pos.getStartPosition(u, imp).toInt(), pos.getEndPosition(u, imp).toInt(), oldOwner, targetOwner)
                val ordered = sites.sortedBy { it.start }
                require(ordered.zipWithNext().none { (a,b) -> a.end > b.start })
                val text = StringBuilder(raw)
                for (e in ordered.asReversed()) text.replace(e.start,e.end,e.to)
                out += Output(f, raw, text.toString(), qualifiers.size)
            }
            require(out.size <= 1) { "Packed-key edits in multiple units require a transactional source writer" }
            return out.singleOrNull()
        }
    }

    private fun edit(s: String, a: Int, b: Int, before: String, after: String): Edit {
        require(a >= 0 && b > a && b <= s.length && s.substring(a,b) == before) { "Packed-key source spelling or preimage differs" }
        return Edit(a,b,before,after)
    }

    private fun replace(source: Path, before: String, after: String) {
        val temp = Files.createTempFile(source.parent, ".packed-key-traits-", ".java.tmp")
        try {
            Files.writeString(temp, after, NOFOLLOW_LINKS, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            val posix = Files.getFileAttributeView(source, java.nio.file.attribute.PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            if (posix != null) Files.setPosixFilePermissions(temp, posix.readAttributes().permissions())
            require(source.toRealPath() == source && read(source, 1048576) == before) { "Native packed-key preimage drift before replace" }
            Files.move(temp, source, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun read(path: Path, limit: Int): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) { "Expected physical packed-key source/input" }
        val bytes = Files.newInputStream(path, StandardOpenOption.READ, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "Packed-key input exceeds scope limit" }
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
    private fun hold(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    companion object {
        private const val oldOwner = "net.minecraft.util.math.BlockPos"
        private const val targetOwner = "net.minecraft.core.BlockPos"
        const val profile = "native-packed-light-key-v1"
        fun optIn(marker: Path?) = marker?.toAbsolutePath()?.normalize()?.let(::Forge1165PackedLightKeyPass)
    }
}

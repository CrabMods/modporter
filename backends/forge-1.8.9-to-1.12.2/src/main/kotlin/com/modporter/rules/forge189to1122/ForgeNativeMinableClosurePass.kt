package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.OpenOption
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Preserve the native block-identity predicate and/or fresh three-int position at proved WorldGenMinable call sites. */
internal class ForgeNativeMinableClosurePass(private val beforeWrite: (Path) -> Unit = {}) : Pass {
    override val name = "Forge native minable identity matcher and fresh integer position"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class UnitSource(val path: Path, val text: String, val unit: CompilationUnit,
                                  val preimage: Forge189SourcePreimage.Snapshot) {
        private val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun at(range: Range, before: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != before.length) return null
            return starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1)?.takeIf { text.startsWith(before, it) }
        }
    }
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val errors = mutableListOf<String>()
        val sources = mutableListOf<UnitSource>()
        try {
            Files.walk(project).use { files ->
                files.filter { p -> Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                    project.relativize(p).none { it.toString() in ignored } }.sorted().forEach { p ->
                    val preimage = Forge189SourcePreimage.capture(p)
                    val text = preimage.text
                    val read = parser.parse(text)
                    val u = read.result.orElse(null)
                    if (!read.isSuccessful || u == null) errors += "Unparsed Java prevents safe native ore source inventory: $p"
                    else sources += UnitSource(p, text, u, preimage)
                }
            }
        } catch (failure: Exception) { return PassResult(name, emptyList(), errors = listOf("Could not inventory ore receivers: ${failure.message}")) }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors = errors)
        val allOwnedNames = sources.flatMap { src -> src.unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } }.toSet()
        if (allOwnedNames.any { it in relevantNames } || sources.any { src ->
                src.unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == "isReplaceableOreGen" }
            }) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        for (src in sources) {
            val u = src.unit
            if (u.imports.any { it.isAsterisk || it.isStatic } || exactImport(u, gen) == null ||
                u.findAll(TypeParameter::class.java).any { it.nameAsString in relevantNames } ||
                u.findAll(VariableDeclarator::class.java).any { it.nameAsString in relevantNames } ||
                u.findAll(Parameter::class.java).any { it.nameAsString in relevantNames } ||
                u.findAll(StringLiteralExpr::class.java).any { it.asString().substringAfterLast('.') in relevantNames }) continue
            val edits = mutableListOf<Edit>()
            fun make(node: Node, before: String, after: String, why: String): Edit? {
                val range = node.range.orElse(null) ?: return null
                val off = src.at(range, before) ?: return null
                return Edit(off, Change(src.path, range.begin.line, why, before, after, Confidence.HIGH, rule))
            }
            val blockMatcherImport = exactImport(u, oldMatcher)
            if (blockMatcherImport != null && u.imports.none { it.name.identifier == newMatcher.substringAfterLast('.') }) {
                val matched = nameUses(u, oldMatcher)
                if (matched.isNotEmpty() && matched.all { scope -> provenMatcher(u, scope) }) {
                    val family = listOf(make(blockMatcherImport.name, oldMatcher, newMatcher, "Relocate native block-identity predicate")) +
                        matched.map { make(it, oldMatcher.substringAfterLast('.'), newMatcher.substringAfterLast('.'),
                            "Preserve same-SRG native null/identity matcher factory") }
                    if (family.all { it != null }) edits += family.filterNotNull()
                }
            }
            val posImport = exactImport(u, oldPos)
            if (posImport != null) {
                val positions = nameUses(u, oldPos)
                if (positions.isNotEmpty() && positions.all { provenInlinePosition(u, it) })
                    make(posImport.name, oldPos, newPos, "Relocate fresh three-int BlockPos passed to native minable generator")
                        ?.let(edits::add)
            }
            if (edits.isEmpty()) continue
            if (write) try {
                var out = src.text
                for ((offset, change) in edits.sortedByDescending { it.offset })
                    out = out.replaceRange(offset, offset + change.before.length, change.after)
                if (!parser.parse(out).isSuccessful) {
                    errors += "Rewritten native ore scope did not parse: ${src.path}"
                    continue
                }
                beforeWrite(src.path)
                Forge189SourcePreimage.replace(src.preimage, out)
            } catch (failure: Exception) {
                errors += "Could not update native ore scope ${src.path}: ${failure.message}"
                continue
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors)
    }

    private fun provenMatcher(u: CompilationUnit, simple: SimpleName): Boolean {
        val qualifier = simple.parentNode.orElse(null) as? NameExpr ?: return false
        val call = qualifier.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val made = call.parentNode.orElse(null) as? ObjectCreationExpr ?: return false
        val method = made.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (call.scope.orElse(null) !== qualifier || call.nameAsString != "forBlock" || call.typeArguments.isPresent ||
            call.arguments.size != 1 || !freshMinable(made) || made.arguments.size != 3 || made.arguments[2] !== call ||
            !direct(made, method) || !unescapedOreSink(u, made, method)) return false
        val argument = call.arguments.single()
        if (argument is FieldAccessExpr && exactImport(u, nativeBlocks) != null &&
            (argument.scope as? NameExpr)?.nameAsString == "Blocks") return true
        return Forge189TypedCallbackScope.bindsNativeFormal(u, method, argument, nativeBlock)
    }

    private fun unescapedOreSink(u: CompilationUnit, made: ObjectCreationExpr, method: MethodDeclaration): Boolean {
        val parent = made.parentNode.orElse(null)
        val call = when (parent) {
            is MethodCallExpr -> if (parent.scope.orElse(null) === made) parent else return false
            is VariableDeclarator -> {
                val name = parent.nameAsString
                val declared = parent.type as? ClassOrInterfaceType ?: return false
                if (parent.initializer.orElse(null) !== made || !simpleType(declared, gen) ||
                    method.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } != 1 ||
                    method.parameters.any { it.nameAsString == name }) return false
                val use = method.findAll(NameExpr::class.java).filter { it.nameAsString == name }.singleOrNull() ?: return false
                val sole = use.parentNode.orElse(null) as? MethodCallExpr ?: return false
                val stmt = sole.parentNode.orElse(null) as? ExpressionStmt ?: return false
                val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return false
                if (sole.scope.orElse(null) !== use || !localBefore(parent, stmt, block)) return false
                sole
            }
            else -> return false
        }
        return direct(call, method) && call.nameAsString == "generate" && !call.typeArguments.isPresent &&
            call.arguments.size == 3 && Forge189TypedCallbackScope.bindsNativeFormal(u, method, call.arguments[0], nativeWorld) &&
            Forge189TypedCallbackScope.bindsNativeFormal(u, method, call.arguments[1], nativeRandom)
    }

    private fun provenInlinePosition(u: CompilationUnit, simple: SimpleName): Boolean {
        val type = simple.parentNode.orElse(null) as? ClassOrInterfaceType ?: return false
        val pos = type.parentNode.orElse(null) as? ObjectCreationExpr ?: return false
        val call = pos.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val recv = call.scope.orElse(null) as? NameExpr ?: return false
        val alias = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == recv.nameAsString }.singleOrNull() ?: return false
        val made = alias.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        val aliasType = alias.type as? ClassOrInterfaceType ?: return false
        if (pos.type !== type || !simpleType(type, oldPos) || pos.scope.isPresent || pos.typeArguments.isPresent ||
            pos.anonymousClassBody.isPresent || pos.arguments.size != 3 || call.nameAsString != "generate" ||
            call.typeArguments.isPresent || call.arguments.size != 3 || call.arguments[2] !== pos ||
            !direct(call, method) || !simpleType(aliasType, gen) || !freshMinable(made) ||
            !localBefore(alias, stmt, block) || method.parameters.any { it.nameAsString == recv.nameAsString } ||
            method.findAll(NameExpr::class.java).none { it === recv } ||
            method.findAll(NameExpr::class.java).any { it.nameAsString == recv.nameAsString && it !== recv } ||
            !Forge189TypedCallbackScope.bindsNativeFormal(u, method, call.arguments[0], nativeWorld) ||
            !Forge189TypedCallbackScope.bindsNativeFormal(u, method, call.arguments[1], nativeRandom)) return false
        return pos.arguments.all { arg ->
            if (arg is IntegerLiteralExpr) true else {
                val n = arg as? NameExpr ?: return@all false
                val v = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == n.nameAsString } ?: return@all false
                val primitive = v.type as? PrimitiveType ?: return@all false
                primitive.type == PrimitiveType.Primitive.INT && v.initializer.isPresent &&
                    method.parameters.none { it.nameAsString == n.nameAsString } && localBefore(v, stmt, block)
            }
        }
    }
    private fun localBefore(v: VariableDeclarator, target: ExpressionStmt, block: BlockStmt): Boolean {
        val decl = v.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        val stmt = decl.parentNode.orElse(null) as? ExpressionStmt ?: return false
        return stmt.parentNode.orElse(null) === block && block.statements.indexOf(stmt) in 0 until block.statements.indexOf(target)
    }
    private fun freshMinable(made: ObjectCreationExpr): Boolean =
        simpleType(made.type, gen) && !made.scope.isPresent && !made.typeArguments.isPresent &&
            !made.anonymousClassBody.isPresent && made.arguments.size in 2..3
    private fun simpleType(type: ClassOrInterfaceType, fq: String): Boolean =
        type.nameAsString == fq.substringAfterLast('.') && !type.scope.isPresent && !type.typeArguments.isPresent && type.annotations.isEmpty()
    private fun exactImport(u: CompilationUnit, fq: String): ImportDeclaration? =
        u.imports.filter { it.name.identifier == fq.substringAfterLast('.') }.singleOrNull()?.takeIf {
            !it.isAsterisk && !it.isStatic && it.nameAsString == fq
        }
    private fun nameUses(u: CompilationUnit, fq: String): List<SimpleName> =
        u.findAll(SimpleName::class.java).filter { it.identifier == fq.substringAfterLast('.') }
    private fun direct(node: Node, method: MethodDeclaration): Boolean =
        generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== method }
            .none { it is TypeDeclaration<*> || it is com.github.javaparser.ast.expr.LambdaExpr ||
                (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }
    private companion object {
        const val oldMatcher = "net.minecraft.block.state.pattern.BlockHelper"
        const val newMatcher = "net.minecraft.block.state.pattern.BlockMatcher"
        const val oldPos = "net.minecraft.util.BlockPos"
        const val newPos = "net.minecraft.util.math.BlockPos"
        const val gen = "net.minecraft.world.gen.feature.WorldGenMinable"
        const val nativeBlocks = "net.minecraft.init.Blocks"
        const val nativeBlock = "net.minecraft.block.Block"
        const val nativeWorld = "net.minecraft.world.World"
        const val nativeRandom = "java.util.Random"
        const val rule = "forge189-native-minable-matcher-position-closure"
        val ignored = setOf(".git", ".gradle", "build")
        val relevantNames = setOf(oldMatcher, newMatcher, oldPos, gen, nativeBlocks, nativeBlock, nativeWorld, nativeRandom)
            .map { it.substringAfterLast('.') }.toSet()
    }
}

/** Check exact authored bytes and identities through a non-truncating, no-follow handle before changing anything. */
internal object Forge189SourcePreimage {
    data class Snapshot(val path: Path, val parentKey: Any, val key: Any, val bytes: ByteArray, val text: String)

    fun capture(raw: Path): Snapshot {
        val path = raw.toAbsolutePath().normalize()
        canonical(path)
        val parentKey = key(Files.readAttributes(path.parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS), true)
        val attrs = attributes(path)
        val fileKey = key(attrs, false)
        require(attrs.size() <= Int.MAX_VALUE) { "Java source is too large for a safe preimage: $path" }
        val bytes = Files.newByteChannel(path, setOf<OpenOption>(READ, NOFOLLOW_LINKS)).use { ch ->
            readExact(ch, attrs.size().toInt())
        }
        val original = Snapshot(path, parentKey, fileKey, bytes,
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
        sameLocation(original)
        return original
    }

    fun replace(snapshot: Snapshot, replacement: String) {
        sameLocation(snapshot)
        Files.newDirectoryStream(snapshot.path.parent).use { directory ->
            // On Linux this anchors the parent descriptor as well as the leaf. The portable path also
            // compares the same parent/file keys and refuses symlinks before any non-truncating open.
            if (directory is SecureDirectoryStream<Path>) {
                require(key(directory.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes(),
                    true) == snapshot.parentKey) { "Source parent changed before write: ${snapshot.path}" }
                val name = snapshot.path.fileName
                val entry = directory.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
                val entryKey = { key(entry.readAttributes(), false) }
                require(entryKey() == snapshot.key) { "Source file identity changed before write: ${snapshot.path}" }
                directory.newByteChannel(name, setOf<OpenOption>(READ, WRITE, NOFOLLOW_LINKS)).use { ch ->
                    verifiedWrite(ch, snapshot, replacement, entryKey)
                }
            } else {
                FileChannel.open(snapshot.path, READ, WRITE, NOFOLLOW_LINKS).use { ch ->
                    verifiedWrite(ch, snapshot, replacement) { key(attributes(snapshot.path), false) }
                }
            }
        }
    }

    private fun verifiedWrite(channel: SeekableByteChannel, snapshot: Snapshot, replacement: String,
                              entryKey: () -> Any) {
        val fileChannel = channel as? FileChannel ?: error("Cannot lock the source write handle: ${snapshot.path}")
        fileChannel.lock().use {
            sameLocation(snapshot)
            require(entryKey() == snapshot.key) { "Source file identity changed before write: ${snapshot.path}" }
            require(readExact(channel, snapshot.bytes.size).contentEquals(snapshot.bytes)) {
                "Source bytes changed since analysis: ${snapshot.path}"
            }
            sameLocation(snapshot)
            require(entryKey() == snapshot.key) { "Source file identity changed before write: ${snapshot.path}" }
            val next = replacement.toByteArray(StandardCharsets.UTF_8)
            try {
                write(channel, next)
            } catch (failure: Exception) {
                try { write(channel, snapshot.bytes) } catch (rollback: Exception) { failure.addSuppressed(rollback) }
                throw failure
            }
        }
    }

    private fun write(ch: SeekableByteChannel, bytes: ByteArray) {
        ch.position(0)
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) if (ch.write(buffer) <= 0) throw IOException("Could not write full source")
        ch.truncate(bytes.size.toLong())
    }

    private fun readExact(ch: SeekableByteChannel, expected: Int): ByteArray {
        require(ch.size() == expected.toLong()) { "Source size changed since analysis" }
        ch.position(0)
        val buf = ByteBuffer.allocate(expected)
        while (buf.hasRemaining()) if (ch.read(buf) <= 0) throw IOException("Could not verify full source preimage")
        require(ch.size() == expected.toLong()) { "Source size changed while checking the preimage" }
        return buf.array()
    }

    private fun canonical(path: Path) {
        require(generateSequence(path) { it.parent }.none(Files::isSymbolicLink) &&
            path.toRealPath(NOFOLLOW_LINKS) == path) { "Source path is not canonical and regular without following links: $path" }
    }

    private fun sameLocation(snapshot: Snapshot) {
        canonical(snapshot.path)
        require(key(Files.readAttributes(snapshot.path.parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS),
            true) == snapshot.parentKey && key(attributes(snapshot.path), false) == snapshot.key) {
            "Source file or parent identity changed before write: ${snapshot.path}"
        }
    }

    private fun attributes(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private fun key(a: BasicFileAttributes, directory: Boolean): Any {
        require(if (directory) a.isDirectory else a.isRegularFile) { "Source is no longer a regular file/directory" }
        return a.fileKey() ?: error("No stable filesystem identity for source preimage")
    }
}

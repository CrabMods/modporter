package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat

/** Scoped native texture symbols and their access transformer, planned and committed together. */
internal class Forge1122TextureCompatibilityPass(
    private val sourceAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val dependencyManifest: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val replace: (Path, ByteArray) -> Unit = ::replaceTextureFile,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 native texture and atlas bindings"
    override val order = 89
    override val abortOnErrors = true
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    override fun isApplicable(projectDir: Path): Boolean = sourceAbi != null && targetAbi != null

    private data class Write(val path: Path, val before: ByteArray?, val after: ByteArray)
    private fun run(dir: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        try {
            val root = dir.toRealPath()
            val javaRoot = root.resolve("src/main/java")
            if (!Files.isDirectory(javaRoot, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
            require(javaRoot.toRealPath().startsWith(root))
            val candidates = Files.walk(javaRoot).use { walk ->
                walk.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }
                    .sorted().map { p -> p to Files.readString(p) }
                    .filter { (_, s) -> s.contains("renderEngine") || (s.contains("LOCATION_BLOCKS_TEXTURE") && s.contains("TextureMap")) ||
                        (s.contains("AbstractTexture") && (s.contains("blurLast") || s.contains("mipmapLast"))) }
                    .toList()
            }
            if (candidates.isEmpty()) return PassResult(name, emptyList())
            val source = Forge1122StatePropertiesPass.verifyAbi(sourceAbi)
            val target = Path.of(requireNotNull(targetAbi)).toRealPath()
            val targetHash = hash(target)
            if (targetHash == TARGET_SERVER)
                return PassResult(name, emptyList(), skipped = listOf("Verified client ABI required for native texture changes"))
            require(targetHash == TARGET_CLIENT) { "Texture compatibility requires the verified Forge 1.16.5 client named ABI" }
            val roots = PinnedSourceRoots.read(dependencyManifest)
            require(roots.none { it.root == javaRoot.toRealPath() }) { "Duplicate texture source root" }
            val src = CombinedTypeSolver(JarTypeSolver(source), JavaParserTypeSolver(javaRoot))
            roots.forEach { src.add(JavaParserTypeSolver(it.root)) }
            src.add(ReflectionTypeSolver())
            val dst = CombinedTypeSolver(JarTypeSolver(target), ReflectionTypeSolver())
            val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(src)))
            fun parsed(text: String) = parser.parse(text).let {
                require(it.isSuccessful && it.result.isPresent) { "Texture source did not parse" }
                it.result.get()
            }
            val pending = mutableListOf<Write>()
            var history = false
            var originalAccess: Pair<Path, ByteArray>? = null
            for ((p, old) in candidates) {
                require(p.toRealPath().startsWith(javaRoot.toRealPath()))
                var current = old
                var count = 0
                if (old.contains("renderEngine")) {
                    val manager = ForgeNativePublicFieldReads.plan(parsed(current), dst, MANAGER_READS)
                    require(manager.held == null) { "${root.relativize(p)}: ${manager.held}" }
                    current = manager.text ?: current
                    count += manager.edits
                }
                if (old.contains("AbstractTexture") && (old.contains("blurLast") || old.contains("mipmapLast"))) {
                    val returned = ForgeNativeLocalReturn.plan(parsed(current), dst, GETTER)
                    require(returned.held == null) { "${root.relativize(p)}: ${returned.held}" }
                    val fields = ForgeTypedNativeFieldRebind.plan(parsed(returned.text ?: current), FIELDS)
                    require(fields.held == null) { "${root.relativize(p)}: ${fields.held}" }
                    // Never publish a getter-only half of the paired texture-owner/AT migration.
                    if (fields.edits != 0) {
                        history = true
                        current = requireNotNull(fields.java)
                        count += fields.edits + returned.count
                    }
                }
                if (old.contains("LOCATION_BLOCKS_TEXTURE") && old.contains("TextureMap")) {
                    val atlas = ForgeNativeStaticValueMove.plan(parsed(current), ATLAS_FIELD)
                    require(atlas.held == null) { "${root.relativize(p)}: ${atlas.held}" }
                    current = atlas.text ?: current
                    count += atlas.edits
                }
                if (current != old) {
                    pending += Write(p, old.toByteArray(), current.toByteArray())
                    changes += Change(p, 1, "Resolved legacy Forge texture bindings ($count uses)",
                        "old native texture symbols", "verified target texture symbols", Confidence.MEDIUM, RULE)
                }
            }
            if (history) {
                val resources = root.resolve("src/main/resources").toRealPath()
                require(resources.startsWith(root))
                val native = dst.solveType(TEX + "Texture")
                val nativeTargetFields = listOf("lastBlur", "lastMipmap")
                require(nativeTargetFields.all { f ->
                    native.allFields.any { it.name == f && !it.isStatic && it.type.describe() == "boolean" &&
                        it.accessSpecifier() == AccessSpecifier.PRIVATE && it.declaringType().qualifiedName == TEX + "Texture" }
                }) { "Exact target Forge private texture history fields not found" }
                val oldAt = Files.walk(resources).use { walk ->
                    walk.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".cfg") }
                        .map { p -> p to Files.readString(p) }
                        .filter { (_, text) -> text.contains(TEX + "AbstractTexture") &&
                            (text.contains("field_174938_d") || text.contains("field_174939_e")) }
                        .toList()
                }.singleOrNull() ?: error("Missing or ambiguous legacy texture AT")
                require(oldAt.second.lineSequence().count { it.substringBefore('#').isNotBlank() } == 2) {
                    "Legacy AT contains unrelated directives; audited migration required"
                }
                originalAccess = oldAt.first to oldAt.second.toByteArray()
                val desired = ForgeLegacyAtFieldRebind.plan(oldAt.second, AT) ?: error("Legacy texture AT contract mismatch")
                val out = resources.resolve("META-INF/accesstransformer.cfg")
                val before = readOptional(out)
                require(before == null || before.contentEquals(desired.toByteArray())) {
                    "Existing target AT would need a reviewed merge"
                }
                if (before == null) {
                    pending.add(0, Write(out, null, desired.toByteArray()))
                    changes += Change(out, 1, "Add paired Forge texture-access directives",
                        "absent", "verified Forge-added member names", Confidence.MEDIUM, RULE)
                }
            }
            if (apply) {
                roots.forEach { it.verify() }
                originalAccess?.let { (path, before) ->
                    require(readOptional(path)?.contentEquals(before) == true) {
                        "Legacy texture AT changed after planning"
                    }
                }
                commit(root, pending)
            }
            return PassResult(name, changes)
        } catch (t: Exception) {
            return PassResult(name, emptyList(), listOf(t.message ?: t.javaClass.simpleName))
        }
    }

    private fun commit(root: Path, edits: List<Write>) {
        val dirs = mutableListOf<Path>()
        val done = mutableListOf<Write>()
        fun verify(e: Write) {
            require(e.path.normalize().startsWith(root) && !Files.isSymbolicLink(e.path)) { "Unsafe texture output path" }
            val parent = e.path.parent
            val existingParent = if (Files.exists(parent, NOFOLLOW_LINKS)) parent else parent.parent
            require(Files.isDirectory(existingParent, NOFOLLOW_LINKS) && existingParent.toRealPath().startsWith(root))
            val content = readOptional(e.path)
            require(if (e.before == null) content == null else content != null && content.contentEquals(e.before)) {
                "Texture transaction input changed after planning"
            }
        }
        edits.forEach(::verify)
        try {
            for (e in edits) {
                verify(e)
                if (!Files.exists(e.path.parent, NOFOLLOW_LINKS)) {
                    Files.createDirectory(e.path.parent)
                    dirs.add(e.path.parent)
                }
                replace(e.path, e.after)
                done += e
            }
        } catch (primary: Exception) {
            for (e in done.asReversed()) try {
                if (e.before == null) Files.delete(e.path) else replaceTextureFile(e.path, e.before)
            } catch (rollback: Exception) { primary.addSuppressed(rollback) }
            for (folder in dirs.asReversed()) try { Files.delete(folder) } catch (rollback: Exception) {
                primary.addSuppressed(rollback)
            }
            val extra = if (primary.suppressed.isEmpty()) "" else "; rollback encountered ${primary.suppressed.size} error(s)"
            throw IllegalStateException("Texture transaction failed$extra: ${primary.message}", primary)
        }
    }

    companion object {
        private const val RULE = "forge1122-1165.texture-transaction"
        private const val TEX = "net.minecraft.client.renderer.texture."
        private const val RL = "net.minecraft.util.ResourceLocation"
        private const val TARGET_SERVER = "05789667ac7e0a807ca7b5e98917d95b5617d1bd7f0bdcab49b8d49fae01d2d2"
        private const val TARGET_CLIENT = "4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8"
        private val MANAGER_READS = listOf(
            "net.minecraft.client.Minecraft",
            "net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher",
        ).map { owner -> ForgeNativePublicFieldReads.Binding(owner,
            "renderEngine", "textureManager", TEX + "TextureManager") }
        private val GETTER = ForgeNativeLocalReturn.Binding(TEX + "TextureManager", "getTexture", listOf(RL),
            TEX + "ITextureObject", TEX + "Texture", TEX + "AbstractTexture")
        private val ATLAS_FIELD = ForgeNativeStaticValueMove.Binding(TEX + "TextureMap", "LOCATION_BLOCKS_TEXTURE",
            TEX + "AtlasTexture", "LOCATION_BLOCKS_TEXTURE", RL)
        private val FIELDS = listOf("blurLast" to "lastBlur", "mipmapLast" to "lastMipmap").map { (o, n) ->
            ForgeTypedNativeFieldRebind.Binding(TEX + "AbstractTexture", o, TEX + "Texture", n, "boolean")
        }
        private val AT = listOf("field_174938_d", "field_174939_e").zip(FIELDS).map { (srg, field) ->
            ForgeLegacyAtFieldRebind.Binding(ForgeLegacyAtFieldRebind.Name(field.oldOwner, srg),
                ForgeLegacyAtFieldRebind.Field(field.oldOwner, field.oldName, "Z"),
                ForgeLegacyAtFieldRebind.Field(field.newOwner, field.newName, "Z"), 2, 1)
        }
    }
}

private fun readOptional(p: Path): ByteArray? {
    if (!Files.exists(p, NOFOLLOW_LINKS)) return null
    require(Files.isRegularFile(p, NOFOLLOW_LINKS)) { "Not a regular texture input: $p" }
    return Files.readAllBytes(p)
}

private fun hash(path: Path): String {
    val md = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(path).use { input ->
        val block = ByteArray(65536)
        while(true) {
            val n = input.read(block)
            if (n < 0) break
            md.update(block, 0, n)
        }
    }
    return HexFormat.of().formatHex(md.digest())
}

private fun replaceTextureFile(path: Path, content: ByteArray) {
    val temp = Files.createTempFile(path.parent, ".texture-stage-", ".tmp")
    try {
        Files.write(temp, content)
        Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally { Files.deleteIfExists(temp) }
}

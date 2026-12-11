package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.util.JavacTask
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import javax.lang.model.element.ElementKind
import javax.lang.model.element.Modifier
import javax.lang.model.element.VariableElement
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Observation only: an old access rule compiling is not evidence that its target member still exists. */
internal class ForgeTypedAtSlotPreview(private val selected: Path) : Pass {
    override val name = "Forge pinned access-transformer field compatibility"
    override val order = Int.MIN_VALUE
    override val registeredRuleIds = setOf(profile)

    override fun apply(projectDir: Path) = PassResult(name, emptyList(), errors = listOf(
        "$name is Analyze-only; no manifest, resource or class is modified"))

    private data class Key(val owner: String, val srg: String)
    private data class Mapping(val srgOwner: String, val mcpName: String)
    private data class Slot(val kind: TypeKind, val modifiers: Set<Modifier>)
    private data class Row(val line: Int, val key: Key?)

    override fun analyze(projectDir: Path): PassResult {
        return try {
            val root = projectDir.toAbsolutePath().normalize()
            require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Expected a canonical physical project" }
            val selection = selected.toAbsolutePath().normalize()
            val manifest = read(selection, 16384)
            val rows = manifest.removeSuffix("\n").split('\n')
            require(rows.size == 6 && rows[0] == profile) {
                "Expected the selected AT profile, paired SDKs, paired MCP-to-SRG maps, and a project-relative cfg path"
            }
            val (oldSdk, targetSdk, oldMap, targetMap) = rows.subList(1,5).map(Path::of)
            val relative = Path.of(rows.last())
            require(!relative.isAbsolute && relative.normalize() == relative && relative.toString().endsWith(".cfg")) {
                "Expected a canonical project-relative .cfg input"
            }
            val cfg = root.resolve(relative).normalize()
            require(cfg.startsWith(root) && cfg != root) { "The selected cfg is outside the project" }
            val text = read(cfg, 65536)
            val expected = mapOf(oldSdk to oldPin, targetSdk to targetPin, oldMap to oldMapPin, targetMap to targetMapPin)
            require(expected.size == 4) { "Each paired AT authority must be independent" }
            fun recheck() {
                expected.forEach { (path, pin) -> require(digest(path) == pin) {
                    "An exact AT SDK or SRG map pin does not match"
                } }
                require(read(selection,16384) == manifest && read(cfg,65536) == text) { "The AT input changed during analysis" }
            }
            recheck()
            val declarations = text.lines().mapIndexedNotNull { index, line ->
                val content = line.substringBefore('#').trim()
                if (content.isEmpty()) null else Row(index+1, publicField.matchEntire(content)?.let {
                    Key(it.groupValues[1].replace('.','/'),it.groupValues[2])
                })
            }
            require(declarations.size <= 512) { "The AT file exceeds the bounded declaration count" }
            val keys = declarations.mapNotNull(Row::key).toSet()
            val duplicates = declarations.mapNotNull(Row::key).groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            val oldAliases = oldMappings(oldMap, keys)
            val targetAliases = targetMappings(targetMap, keys)
            val oldSlots = slots(oldSdk, oldAliases)
            val targetSlots = slots(targetSdk, targetAliases)
            recheck()
            val decision = RuleExecution()
            declarations.forEach { row ->
                val entry = decision.match(profile,cfg,row.line)
                val old = oldSlots[row.key]
                val new = targetSlots[row.key]
                val reason = when {
                    row.key == null -> "AT line is outside the audited single public-field form (method, finality, wildcard or other syntax)"
                    row.key in duplicates -> "Repeated AT entry cannot be certified in this preview"
                    old == null -> "No exact old declared field matches the supplied owner and SRG name"
                    new == null -> "Target owner has no exact declared field with the original SRG name"
                    old != new -> "The target AT slot changed descriptor or declaration flags"
                    old.kind != TypeKind.INT || old.modifiers != setOf(Modifier.PRIVATE) ->
                        "Only private non-static mutable int fields are covered by the native AT packaging proof"
                    else -> null
                }
                if (reason == null) entry.accept() else entry.refuse(reason)
            }
            decision.recordIn(PassResult(name, emptyList(), notes = listOf(ReportNote("AT review only",
                "Accepted entries resolve to identical old/target private instance int slots. Forge 2859 was separately tested with one correctly packaged FMLAT entry; this preview neither packages the checked input nor asserts gameplay or compatibility of a whole configuration."
            ))))
        } catch (e: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Invalid pinned AT input"))
        } catch (e: IOException) {
            PassResult(name, emptyList(), errors = listOf("The pinned AT input could not be read: " + e.javaClass.simpleName))
        }
    }

    private fun oldMappings(map: Path, keys: Set<Key>): Map<Key, Mapping> {
        val found = mutableMapOf<Key, Mapping>()
        read(map, 16 * 1024 * 1024).lineSequence().filter { it.startsWith("FD: ") }.forEach { line ->
            val p = line.trim().split(whitespace)
            require(p.size == 3) { "Malformed old field map" }
            val named = p[1]
            val stable = p[2]
            val owner = stable.substringBeforeLast('/')
            val key = Key(owner,stable.substringAfterLast('/'))
            if (key in keys && named.substringBeforeLast('/') == owner)
                require(found.put(key,Mapping(owner,named.substringAfterLast('/'))) == null) { "Non-unique old SRG member" }
        }
        return found
    }

    private fun targetMappings(map: Path, keys: Set<Key>): Map<Key, Mapping> {
        val found = mutableMapOf<Key, Mapping>()
        var namedOwner: String? = null
        var stableOwner: String? = null
        read(map, 16 * 1024 * 1024).lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val p = line.trim().split(whitespace)
            if (!line.first().isWhitespace()) {
                require(p.size == 2) { "Malformed target AT class map" }
                namedOwner = p[0]
                stableOwner = p[1]
            } else if (p.size == 2 && namedOwner != null && namedOwner == stableOwner) {
                val owner = requireNotNull(stableOwner)
                val key = Key(owner,p[1])
                if (key in keys) require(found.put(key,Mapping(owner,p[0])) == null) { "Non-unique target SRG member" }
            }
        }
        return found
    }

    private fun slots(sdk: Path, aliases: Map<Key, Mapping>): Map<Key, Slot> {
        if (aliases.isEmpty()) return emptyMap()
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A JDK is required for AT owner proof" }
        JarFile(sdk.toFile(),false).use { jar ->
            val attr = jar.manifest?.mainAttributes
            require(attr?.getValue("Class-Path") == null && attr?.getValue("Multi-Release") == null &&
                jar.getJarEntry("META-INF/INDEX.LIST") == null &&
                jar.stream().noneMatch { it.name.startsWith("META-INF/versions/", ignoreCase = true) }) {
                "The AT SDK has indirect class-resolution inputs"
            }
            val diagnostic = DiagnosticCollector<JavaFileObject>()
            compiler.getStandardFileManager(diagnostic,null,UTF_8).use { manager ->
                manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
                val witness = object : SimpleJavaFileObject(URI.create("string:///ModPorterAtSymbols.java"),JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = "final class ModPorterAtSymbols {}"
                }
                val javac = compiler.getTask(null,manager,diagnostic,listOf("-proc:none","-classpath",sdk.toString()),null,listOf(witness)) as JavacTask
                javac.parse()
                javac.analyze()
                val resolved = aliases.mapNotNull { (key,mapping) ->
                    if (jar.getJarEntry(mapping.srgOwner+".class") == null) return@mapNotNull null
                    val owner = javac.elements.getTypeElement(mapping.srgOwner.replace('/','.')) ?: return@mapNotNull null
                    if (!owner.qualifiedName.contentEquals(mapping.srgOwner.replace('/','.'))) return@mapNotNull null
                    val member = owner.enclosedElements.filterIsInstance<VariableElement>()
                        .singleOrNull { it.kind == ElementKind.FIELD && it.simpleName.contentEquals(mapping.mcpName) }
                        ?: return@mapNotNull null
                    require(member.enclosingElement == owner) { "AT field is not declared on the audited native owner" }
                    key to Slot(member.asType().kind,member.modifiers.toSet())
                }.toMap()
                require(diagnostic.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) { "AT SDK diagnostics prevent exact owner proof" }
                return resolved
            }
        }
    }

    private fun physical(path: Path) {
        require(path.isAbsolute && path.normalize() == path && path.toRealPath() == path &&
            Files.isRegularFile(path, NOFOLLOW_LINKS)) { "AT inputs must be canonical physical regular files" }
    }

    private fun read(path: Path, limit: Int): String {
        physical(path)
        val bytes = Files.newInputStream(path,READ,NOFOLLOW_LINKS).use { it.readNBytes(limit+1) }
        require(bytes.size <= limit) { "An AT input exceeds its byte bound" }
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun digest(path: Path): String {
        physical(path)
        val sha = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,READ,NOFOLLOW_LINKS).use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                sha.update(buffer,0,n)
            }
        }
        return HexFormat.of().formatHex(sha.digest())
    }

    companion object {
        const val profile = "forge1122-typed-at-slot-preview-v1"
        private const val oldPin = "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
        private const val targetPin = "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val oldMapPin = "a8486671a5e85153773eaac313f8babd1913b41524b45e92d42e6cf019e658eb"
        private const val targetMapPin = "ce0236398c345807f5edecca4e5364ec7dff796df06fc7b2a46710f8b6e3f650"
        private val whitespace = Regex("\\s+")
        private val publicField = Regex("public\\s+([\\w$]+(?:\\.[\\w$]+)+)\\s+(field_\\d+_[A-Za-z0-9_]+)")
    }
}

package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Properties

/**
 * One explicit stock .lang resource, or the complete lang directory of the selected namespace.
 * This is a new external resource tree. No author files or existing JSON are overwritten.
 */
internal class Forge1122LegacyLangResourceStage(
    private val input: Path,
    private val output: Path,
    private val group: Boolean = false,
) : ProjectScopedPass {
    private val rule = if (group) GROUP_RULE else RULE
    override val name = if (group) "Forge language directory staging" else "Forge legacy language resource staging"
    override val order = 0
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(rule)
    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun execute(projectDir: Path, produce: Boolean): PassResult {
        val execution = RuleExecution()
        // One match is the whole selected scope. Each emitted resource is one reported change.
        val match = execution.match(rule, input, 1)
        val result = try {
            val plan = prepare(projectDir)
            val changes = plan.resources.map {
                Change(it.target, 1, "Stage translations as a target JSON resource",
                    it.source.toString(), it.target.toString(), Confidence.HIGH, rule)
            }
            if (produce) plan.install()
            PassResult(name, changes, notes = listOf(ReportNote("Language resources",
                "Original .lang files retained. Custom loaders, pack order, renamed keys and live reload are not verified.")))
        } catch (e: Exception) {
            match.refuse(e.message?.takeIf { it.isNotBlank() } ?: "Unable to prove language resource conversion")
            return execution.recordIn(PassResult(name, emptyList()))
        }
        match.accept()
        return execution.recordIn(result)
    }

    private fun members(): List<Path> {
        require(input.parent.toRealPath() == input.parent) { "Language directory changed" }
        if (!group) {
            require(!Files.exists(input.resolveSibling(jsonName(input)), NOFOLLOW_LINKS)) {
                "An existing JSON resource owns this locale; automatic precedence or merge is held"
            }
            return listOf(input)
        }
        val paths = Files.list(input.parent).use { it.limit(MAX_LOCALES + 1L).sorted().toList() }
        require(paths.size <= MAX_LOCALES && input in paths) { "Language directory is empty, changed or too large" }
        require(paths.all { locale.matches(it.fileName.toString()) }) {
            "A closed language directory must contain only lowercase .lang files; existing JSON and unknown files are held"
        }
        return paths
    }

    internal fun prepare(projectDir: Path): Plan {
        val root = projectDir.toRealPath()
        val assets = root.resolve("src/main/resources/assets")
        require(input.isAbsolute && input.normalize() == input && input.startsWith(assets) &&
            input.toRealPath() == input && Files.isRegularFile(input, NOFOLLOW_LINKS)) {
            "Expected a canonical project language resource"
        }
        val relative = assets.relativize(input)
        require(relative.nameCount == 3 && namespace.matches(relative.getName(0).toString()) &&
            relative.getName(1).toString() == "lang" && locale.matches(relative.fileName.toString())) {
            "Expected assets/<namespace>/lang/<locale>.lang with a native lowercase resource name"
        }
        require(output.isAbsolute && output.normalize() == output && output.parent != null &&
            output.parent.toRealPath() == output.parent && !output.startsWith(root) && !Files.exists(output, NOFOLLOW_LINKS)) {
            "Language staging requires a new external directory with a canonical existing parent"
        }
        val targetDir = output.resolve(root.relativize(input.parent))
        var total = 0
        val files = members().map { path ->
            val bytes = read(path)
            total += bytes.size
            require(total <= MAX_GROUP) { "Selected language directory exceeds size limit" }
            val projected = try {
                parse(bytes, allowEnhanced = group)
            } catch (e: Exception) {
                throw IllegalArgumentException(path.fileName.toString() + ": " + (e.message ?: "unsupported language data"), e)
            }
            Resource(path, bytes, targetDir.resolve(jsonName(path)), projected)
        }
        return Plan(files).also { it.verify() }
    }

    internal class Resource(val source: Path, private val before: ByteArray, val target: Path, val json: String) {
        fun matches(bytes: ByteArray) = bytes.contentEquals(before)
    }

    internal inner class Plan(val resources: List<Resource>) {
        fun verify() {
            require(members() == resources.map { it.source } && resources.all { it.matches(read(it.source)) }) {
                "Selected language files or directory membership changed"
            }
        }

        fun install() {
            val owned = ConfigBootstrapOwnedWrites()
            try {
                verify()
                owned.createDirectory(output)
                var parent = output
                for (part in output.relativize(resources.first().target.parent)) {
                    parent = parent.resolve(part)
                    owned.createDirectory(parent)
                }
                resources.forEach { owned.createText(it.target, it.json) }
                verify()
                require(resources.all { it.target.toRealPath() == it.target &&
                    Files.isRegularFile(it.target, NOFOLLOW_LINKS) && Files.readString(it.target) == it.json }) {
                    "Staged translations changed during installation"
                }
            } catch (e: Exception) {
                owned.rollback(e)
                throw e
            }
        }
    }

    companion object {
        const val RULE = "forge1122-1165.legacy-lang-resource"
        const val GROUP_RULE = "forge1122-1165.legacy-lang-group"
        internal const val MAX_LOCALES = 256
        private const val MAX_FILE = 2 * 1024 * 1024
        internal const val MAX_GROUP = 8 * 1024 * 1024
        internal val namespace = Regex("[a-z0-9_.-]+")
        internal val locale = Regex("[a-z0-9_]+[.]lang")
        internal fun jsonName(path: Path) = path.fileName.toString().removeSuffix(".lang") + ".json"

        internal fun read(path: Path): ByteArray {
            require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
                "Not a canonical regular language file: " + path.fileName
            }
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(MAX_FILE + 1) }
            require(bytes.size <= MAX_FILE) { "Language resource exceeds size limit: " + path.fileName }
            return bytes
        }

        // Both stock loaders lower these to %s. Forge enhanced .lang bypasses the old stock reader.
        private val convertedByTarget = Regex("""%(\d+\$)?[\d.]*[df]""")

        internal fun parse(bytes: ByteArray, allowEnhanced: Boolean = false): String {
            val source = bytes.decodeToString(throwOnInvalidSequence = true)
            require(!source.startsWith('\uFEFF') && '\u0000' !in source) {
                "BOM and NUL are outside the verified language grammar"
            }
            val enhanced = source.lineSequence().any { line ->
                line.startsWith('#') && line.substring(1).trim { it <= ' ' } == "PARSE_ESCAPES"
            }
            val result = linkedMapOf<String, JsonPrimitive>()
            if (enhanced) {
                require(allowEnhanced) { "Forge enhanced Properties mode requires explicit legacy-lang-group staging" }
                // Forge 14.23.5.2859 FMLCommonHandler.loadLanguage uses UTF-8 Reader, not the
                // ISO-8859-1 Properties.load(InputStream) overload. It does not normalize %d or %f.
                // JDK 8 and newer Properties readers disagree about empty continuations and
                // comment lines ending in a backslash. Do not silently discard keys on the host JDK.
                require(source.lineSequence().none { line ->
                    val part = line.trimStart(' ', '\t', '\u000c')
                    part.endsWith('\\') &&
                        (part.startsWith('#') || part.startsWith('!') || part.all { it == '\\' })
                }) { "Ambiguous enhanced language continuation across Java versions" }
                val properties = Properties()
                source.reader().use { properties.load(it) }
                for (key in properties.stringPropertyNames().sorted()) {
                    val value = properties.getProperty(key)
                    require(!convertedByTarget.containsMatchIn(value)) {
                        "Forge enhanced translation would change numeric format in target reader"
                    }
                    // A valid UTF-8 input may still decode a lone surrogate through a Properties escape.
                    key.encodeToByteArray(throwOnInvalidSequence = true)
                    value.encodeToByteArray(throwOnInvalidSequence = true)
                    require('\u0000' !in key && '\u0000' !in value) { "NUL in decoded translation" }
                    result[key] = JsonPrimitive(value)
                }
            } else {
                source.lineSequence().forEach { line ->
                    if (!line.startsWith('#')) {
                        val eq = line.indexOf('=')
                        if (eq >= 0) result[line.substring(0, eq)] = JsonPrimitive(line.substring(eq + 1))
                    }
                }
            }
            // Store raw values: the target stock reader performs its own percent normalization.
            return JsonObject(result).toString() + "\n"
        }
    }
}

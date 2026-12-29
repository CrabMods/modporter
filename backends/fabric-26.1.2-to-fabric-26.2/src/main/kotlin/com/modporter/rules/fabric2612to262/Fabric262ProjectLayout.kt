package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.StagedProject
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

internal object Fabric262ProjectLayout {
    val receiverNames = setOf("project", "rootProject", "ext", "extra", "dependencies")

    /** Inspect the complete script, including embedded closures and split declarations. */
    fun shadowsReceiver(tokens: List<GradleDslToken>, source: String): Boolean {
        fun direct(i: Int) = tokens[i].kind == GradleDslTokenKind.IDENTIFIER &&
            tokens[i].text.removeSurrounding("`") in receiverNames &&
            tokens.getOrNull(i - 1)?.text !in setOf(".", "?.")

        // Match binding slots, not the receiver of a qualified expression or a type name.
        fun binds(from: Int, end: Int) = (from until end).any { i ->
            direct(i) && (i + 1 == end || tokens[i + 1].text in setOf(",", ")", ":"))
        }

        val opens = ArrayDeque<Int>()
        for ((i, token) in tokens.withIndex()) {
            val previous = tokens.getOrNull(i - 1)
            val next = tokens.getOrNull(i + 1)
            val open = opens.lastOrNull()
            when (token.text) {
                "(", "[", "{" -> opens.addLast(i)
                ")", "]", "}" -> {
                    if (open == null) continue
                    opens.removeLast()
                    if (token.text != ")") continue
                    val prefix = tokens.getOrNull(open - 1)?.text
                    if (prefix == "for") {
                        val end = (open + 1 until i).firstOrNull { tokens[it].text in setOf("in", ":", ";") }
                        if (end != null && binds(open + 1, end)) return true
                    }
                    val loopTuple = prefix == "(" && tokens.getOrNull(open - 2)?.text == "for"
                    if ((loopTuple || prefix in setOf("def", "val", "var") || next?.text in setOf("=", "->")) &&
                        binds(open + 1, i)) return true
                }
                "->" -> {
                    if (open != null && tokens[open].text == "{" && binds(open + 1, i)) return true
                    if (i > 0 && direct(i - 1)) return true
                }
                else -> {
                    if (!direct(i)) continue
                    if (next?.kind == GradleDslTokenKind.ASSIGN || previous?.text in setOf("def", "val", "var")) {
                        return true
                    }
                    // Uninitialized Groovy declarators can precede or follow an initializer.
                    // Commas in argument lists and collection literals are not declarators.
                    if (open != null && tokens[open].text != "{") continue
                    if (next?.text == "," && (previous?.kind == GradleDslTokenKind.IDENTIFIER ||
                            previous?.text in setOf(">", ">>", "]"))) return true
                    if (previous?.text == "," && (next == null || next.text in setOf(",", ";", "}") ||
                            (token.endOffset until next.startOffset).any { source[it] == '\n' || source[it] == '\r' })) {
                        return true
                    }
                }
            }
        }
        return false
    }

    /** Check each declarator, excluding commas inside calls, lists and embedded closures. */
    fun shadows(stmt: GradleDslStatement, name: String): Boolean {
        val tokens = stmt.tokens
        // A trailing closure ends a parser statement even when another declarator follows it.
        val declaration = stmt.statementKind == GradleDslStatementKind.VARIABLE_DECLARATION ||
            tokens.firstOrNull()?.kind == GradleDslTokenKind.COMMA
        if (tokens.any { it.kind == GradleDslTokenKind.COMMA }) {
            var depth = 0
            for ((i, token) in tokens.withIndex()) {
                when (token.text) {
                    "(", "[", "{" -> depth++
                    ")", "]", "}" -> depth--
                    "," -> {
                        if (depth != 0 || tokens.getOrNull(i + 1)?.text?.removeSurrounding("`") != name) continue
                        // Qualified and generic Groovy types can be classified as expressions.
                        val next = tokens.getOrNull(i + 2)?.kind
                        if (next == GradleDslTokenKind.ASSIGN ||
                            declaration && (next == null || next == GradleDslTokenKind.COMMA)) return true
                    }
                }
            }
        }
        val lhs = tokens.takeWhile { it.kind != GradleDslTokenKind.ASSIGN }
        val index = lhs.indices.firstOrNull { i ->
            lhs[i].text.removeSurrounding("`") == name &&
                (name !in receiverNames || lhs.getOrNull(i - 1)?.text !in setOf(".", "?."))
        } ?: return false
        if (stmt.statementKind == GradleDslStatementKind.ASSIGNMENT || stmt.headName == "import") {
            return index == lhs.lastIndex
        }
        if (stmt.statementKind == GradleDslStatementKind.VARIABLE_DECLARATION || stmt.headName == "fun") {
            // A parameter of an unrelated method cannot shadow a build-level call.
            return lhs.take(index).none { it.text == "(" || it.text == ":" } ||
                lhs.getOrNull(1)?.text == "("
        }
        // Groovy typed method or generic closure declaration.
        return index > 0 && lhs[index - 1].let { it.kind == GradleDslTokenKind.IDENTIFIER || it.text == ">" } &&
            (stmt.trailingBlock != null && lhs.getOrNull(index + 1)?.text == "(" ||
                index == lhs.lastIndex && lhs.size < stmt.tokens.size)
    }

    data class MixinDeclaration(
        val configName: String,
        val environment: String,
        val configPath: Path,
        val packageName: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    )

    data class ProjectInfo(
        val root: Path,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val fabricModJson: Path?,
        val modId: String?,
        val mixinDeclarations: List<MixinDeclaration>,
        val buildGradleFile: Path?,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
    ) {
        val properties by lazy { parseProperties(root) }
        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                buildList<Path> { collectJava(root, dir, this) }
            }.distinct().sorted()
    }

    private fun collectJava(root: Path, dir: Path, files: MutableList<Path>) {
        Files.list(StagedProject.owned(root, dir)).use { entries ->
            entries.forEach { entry ->
                StagedProject.checkEntry(entry)
                if (entry.isDirectory()) collectJava(root, entry, files)
                else if (entry.extension == "java") files.add(entry)
            }
        }
    }

    private fun child(root: Path, base: Path, raw: String): Path {
        // Treat Windows roots, drive-relative paths, ADS, and separators identically on Unix.
        require(raw.isNotBlank() && raw == raw.trim() && !raw.startsWith('/') &&
            raw.none { it in "\\:\u0000$" } && raw.split('/').none {
                it == ".." || it == "." || it.endsWith(' ') || it.endsWith('.')
            }) { "Unsafe project-relative resource or source path" }
        val target = base.resolve(raw)
        require(target.startsWith(base) && target != base) { "Escaping project path" }
        return StagedProject.owned(root, target)
    }

    private fun sourceRoots(root: Path, text: String, dialect: GradleDslDialect): Map<String, List<Path>> {
        val roots = listOf("main", "client").flatMap { scope ->
            listOf("java", "resources").map { kind ->
                "sourceSets.$scope.$kind" to linkedSetOf(child(root, root, "src/$scope/$kind"))
            }
        }.toMap()
        val doc = GradleDslParser.parse(text, dialect).requireBalanced()
        require(doc.allStatements.none { shadows(it, "file") || shadows(it, "projectDir") } &&
            doc.allBlocks.none { block -> block.closureParameters.any { it in setOf("file", "projectDir") } }) {
            "Shadowed Gradle source root binding"
        }
        val operations = setOf("srcDir", "srcDirs", "setSrcDirs")
        val message = "Opaque Gradle source root declaration"

        fun visit(statements: List<GradleDslStatement>, parent: String) {
            for (stmt in statements) {
                val tokens = stmt.tokens
                val head = stmt.headName.orEmpty()
                val receiver = if (parent.isEmpty()) head else "$parent.$head"
                val inSources = parent == "sourceSets" || parent.startsWith("sourceSets.")
                val relevant = inSources || tokens.any { it.text == "sourceSets" || it.text in operations }
                val block = stmt.trailingBlock
                if (block != null) {
                    if (relevant) {
                        require(block.closureParameters.isEmpty() && tokens.joinToString("") { it.text } == head &&
                            roots.keys.any { it == receiver || it.startsWith("$receiver.") }) { message }
                    }
                    visit(block.statements, receiver.ifEmpty { "<unknown>" })
                    continue
                }
                if (!relevant) continue
                // Loom's mods block can consume these sets without changing their roots.
                if (parent.startsWith("loom.mods.") && head == "sourceSet") {
                    val args = tokens.drop(1).map { it.text }
                    if (listOf("main", "client").any { scope ->
                        val ref = listOf("sourceSets", ".", scope)
                        args == ref || args == listOf("(") + ref + ")"
                    }) continue
                }
                val method = receiver.substringAfterLast('.')
                val selected = roots[receiver.substringBeforeLast('.')]
                require(selected != null && method in operations) { message }
                var i = head.split('.').size * 2 - 1
                require(tokens.take(i).joinToString("") { it.text } == head) { message }
                fun take(value: String): Boolean {
                    if (tokens.getOrNull(i)?.text != value) return false
                    i++
                    return true
                }
                val assign = take("=")
                val append = take("+=")
                require(!(assign || append) || method == "srcDirs") { message }
                val call = take("(")
                val list = take("[")
                val factory = !list && (take("listOf") || take("setOf"))
                if (factory) require(take("(")) { message }
                val values = mutableListOf<Path>()
                do {
                    val file = take("file")
                    if (file) require(take("(")) { message }
                    val tok = requireNotNull(tokens.getOrNull(i++)) { message }
                    require('\\' !in tok.text) { message }
                    val literal = requireNotNull(tok.unquotedLiteralOrNull(dialect)) { message }
                    values.add(child(root, root, literal))
                    if (file) require(take(")")) { message }
                } while (take(","))
                if (list) require(take("]")) { message }
                if (factory) require(take(")")) { message }
                if (call) require(take(")")) { message }
                require(i == tokens.size && (method != "srcDir" || values.size == 1)) { message }
                if (assign || method == "setSrcDirs") selected.clear()
                selected.addAll(values)
            }
        }
        visit(doc.topLevelStatements, "")
        return listOf("java", "resources").associateWith { kind ->
            roots.filterKeys { it.endsWith(".$kind") }.values.flatten().distinct().filter { it.isDirectory() }
        }
    }

    fun parseProperties(projectDir: Path): Map<String, String> {
        val f = child(projectDir, projectDir, "gradle.properties")
        if (!f.isRegularFile()) return emptyMap()
        return parseProperties(f.readText())
    }

    fun parseProperties(text: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            require(!line.endsWith('\\')) { "Opaque multiline Gradle property" }
            val eq = line.indexOfFirst { it == '=' || it == ':' || it.isWhitespace() }
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            require('\\' !in key) { "Opaque Gradle property key" }
            require(key !in out) { "Duplicate Gradle property" }
            out[key] = line.substring(eq).trim().removePrefix("=").removePrefix(":").trim()
        }
        return out
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val groovyFile = child(root, root, "build.gradle")
        val ktsFile = child(root, root, "build.gradle.kts")
        require(!groovyFile.isRegularFile() || !ktsFile.isRegularFile()) { "Ambiguous Gradle build files" }
        val buildFile = when {
            groovyFile.isRegularFile() -> groovyFile
            ktsFile.isRegularFile() -> ktsFile
            else -> null
        }
        val buildText = buildFile?.readText()
        val isKotlinDsl = buildFile?.fileName?.toString() == "build.gradle.kts"

        val roots = sourceRoots(root, buildText.orEmpty(),
            if (isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY)
        val javaRoots = roots.getValue("java")
        val resRoots = roots.getValue("resources")
        val descriptors = resRoots.map { child(root, it, "fabric.mod.json") }.filter { it.isRegularFile() }
        require(descriptors.size <= 1) { "Ambiguous fabric.mod.json source roots" }
        val fmj = descriptors.singleOrNull()
        child(root, root, "gradle/wrapper/gradle-wrapper.properties")
        for (dir in resRoots) {
            for (name in listOf("assets", "data", "pack.mcmeta")) child(root, dir, name)
        }
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        if (fmj != null) {
            val obj = try {
                Json.parseToJsonElement(fmj.readText()).jsonObject
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid fabric.mod.json")
            }
            modId = obj["id"]?.jsonPrimitive?.content
            val arr = obj["mixins"]
            if (arr != null) {
                require(arr is JsonArray) { "Expected a mixin configuration array" }
                for (el in arr) {
                    val config = (if (el is JsonObject) el["config"] else el) as? JsonPrimitive
                    require(config != null && config.isString) { "Invalid mixin config declaration" }
                    val cfgName = config.content
                    val env = (el as? JsonObject)?.get("environment")?.jsonPrimitive?.content ?: "*"
                    val configs = resRoots.map { child(root, it, cfgName) }.filter { it.isRegularFile() }
                    require(configs.size == 1) { "Missing or ambiguous mixin configuration" }
                    val cfgPath = configs.single()
                    val cfgObj = try {
                        Json.parseToJsonElement(cfgPath.readText()).jsonObject
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException("Invalid mixin configuration JSON")
                    }
                    mixins.add(
                        MixinDeclaration(
                            configName = cfgName,
                            environment = env,
                            configPath = cfgPath,
                            packageName = cfgObj.get("package")?.jsonPrimitive?.content,
                            required = cfgObj.get("required")?.jsonPrimitive?.booleanOrNull ?: true,
                            commonMixins = (cfgObj.get("mixins") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            clientMixins = (cfgObj.get("client") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            serverMixins = (cfgObj.get("server") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                        )
                    )
                }
            }
        }
        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            fabricModJson = fmj,
            modId = modId,
            mixinDeclarations = mixins,
            buildGradleFile = buildFile,
            buildGradleText = buildText,
            isKotlinDsl = isKotlinDsl,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        val info = inspect(root)
        return info.buildGradleFile != null && (info.fabricModJson != null || info.buildGradleText?.contains("fabric-loom") == true)
    }
}

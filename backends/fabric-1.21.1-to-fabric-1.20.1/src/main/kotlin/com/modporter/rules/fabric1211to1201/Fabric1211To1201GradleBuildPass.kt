package com.modporter.rules.fabric1211to1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import com.modporter.core.pipeline.ProjectFiles
import com.modporter.core.pipeline.TransactionalPass

/**
 * Backports Yarn Fabric 1.21.1 Gradle/Loom/resources (Gradle 9.7.0, Loom-remap 1.18.2, Java 21)
 * to Yarn Fabric 1.20.1 (Gradle 8.10.2, fabric-loom 1.8.13, Java 17, Loader >=0.16.10).
 */
internal class Fabric1211To1201GradleBuildPass(
    private val sdk: Fabric1211To1201SdkContext,
) : ProjectScopedPass, TransactionalPass {
    override val name = "Fabric 1.21.1 -> 1.20.1 Gradle & Resources"
    override val order = 10
    override val migratesBuildRoot = true

    // A refused build must stop the pipeline before the typed pass rewrites Java.
    // All staged edits belong to one execute call, with no resources to release.
    override fun finishProject(projectDir: Path) = Unit

    override val registeredRuleIds = setOf(
        "fabric.b1211.gradle-wrapper",
        "fabric.b1211.loom-plugin",
        DATAGEN_RULE,
        YARN_RULE,
        "fabric.b1211.java-release",
        "fabric.b1211.gradle-properties",
        "fabric.b1211.dependency-coord",
        "fabric.b1211.fabric-mod-json",
        "fabric.b1211.mixin-compat-level",
        "fabric.b1211.pack-mcmeta",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        private const val YARN_RULE = "fabric.b1211.literal-yarn"
        private const val DATAGEN_RULE = "fabric.b1211.loom-datagen"
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"
        const val TARGET_JAVA = 17

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "fabricApiVersion" to "fabric-api",
            "loader_version" to "fabricloader",
            "loaderVersion" to "fabricloader",
            "modmenu_version" to "modmenu",
            "mod_menu_version" to "modmenu",
            "modMenuVersion" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "clothConfigVersion" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-1.21.1-fabric:" to ("jei" to "mezz.jei:jei-1.20.1-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1211To1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    // Keep quoted text and comments opaque. This is a deliberately small grammar for
    // the top-level Groovy Fabric API DSL, not a general Gradle expression evaluator.
    private val groovyToken = Regex(
        "(?s)//[^\\r\\n]*|/\\*.*?\\*/|'''(?:\\\\.|(?!''').)*+'''|\"\"\"(?:\\\\.|(?!\"\"\").)*+\"\"\"|" +
            "'(?:\\\\.|[^'\\\\])*+'|\"(?:\\\\.|[^\"\\\\])*+\"|[\\w$]+|\\S"
    )

    // A literal mappings coordinate bypasses gradle.properties. Only a direct, standalone
    // declaration in the root dependencies block can be tied to this project's SDK pair.
    private fun backportLiteralYarn(
        script: String, file: Path, changes: MutableList<Change>, execution: RuleExecution,
    ): String {
        if ("net.fabricmc:yarn:" !in script) return script
        val tokens = groovyToken.findAll(script).filterNot {
            it.value.startsWith("//") || it.value.startsWith("/*")
        }.toList()
        fun token(i: Int) = tokens.getOrNull(i)?.value
        val sites = tokens.indices.filter { token(it) == "mappings" && token(it - 1) != "." }
        val literal = sites.firstOrNull { i ->
            val value = token(i + if (token(i + 1) == "(") 2 else 1) ?: return@firstOrNull false
            value.drop(1).startsWith("net.fabricmc:yarn:") && !value.drop(1).startsWith("net.fabricmc:yarn:$")
        } ?: return script
        val line = 1 + script.take(tokens[literal].range.first).count { it == '\n' }
        fun reject(reason: String): String {
            execution.match(YARN_RULE, file, line).refuse("[UNSUPPORTED_LOADER_API] Cannot bind literal Yarn mappings: $reason")
            return script
        }
        val stack = mutableListOf<Int>()
        for (i in 0 until literal) {
            when (token(i)) {
                "{" -> stack.add(i)
                "}" -> if (stack.isEmpty()) return reject("unbalanced scope") else stack.removeAt(stack.lastIndex)
            }
        }
        // Reject an unbraced conditional even if the guard is on the preceding line.
        fun guarded(i: Int): Boolean {
            if (token(i - 1) != ")") return false
            var depth = 0
            for (j in i - 1 downTo 0) {
                when (token(j)) {
                    ")" -> depth++
                    "(" -> if (--depth == 0) return token(j - 1) in setOf("if", "while", "for")
                }
            }
            return true
        }
        val block = stack.singleOrNull() ?: return reject("expected root dependencies block")
        fun startsLine(i: Int) = script.substring(0, tokens[i].range.first).substringAfterLast('\n').isBlank()
        if (sites.size != 1 || token(block - 1) != "dependencies" || guarded(block - 1) || guarded(literal) ||
            !startsLine(block - 1) || !startsLine(literal) ||
            token(block - 2) in setOf(".", "=", "else") || token(literal - 1) in setOf(".", "=", "else", "+")
        ) {
            return reject("ambiguous or conditional declaration")
        }
        val call = token(literal + 1) == "("
        val arg = literal + if (call) 2 else 1
        val end = arg + if (call) 1 else 0
        if (call && token(end) != ")") return reject("expected one argument")
        val tail = script.substring(tokens[end].range.last + 1).substringBefore('\n').trim()
        if ((tail.isNotEmpty() && !tail.startsWith("//")) || token(end + 1) in setOf(".", "+", "{", "?")) {
            return reject("computed coordinate or trailing configuration")
        }
        val value = tokens[arg]
        val source = value.value.drop(1).dropLast(1)
        val from = sdk.sourceYarnVersion ?: return reject("missing verified source Yarn artifact")
        val to = sdk.targetYarnVersion ?: return reject("missing verified target Yarn artifact")
        if (source != "net.fabricmc:yarn:$from:v2") return reject("coordinate disagrees with SDK pair")
        val target = "net.fabricmc:yarn:$to:v2"
        changes.add(Change(file, line, "Retarget literal Yarn mappings from the SDK pair", source, target, Confidence.HIGH, YARN_RULE))
        execution.match(YARN_RULE, file, line).accept()
        return script.replaceRange(value.range.first + 1, value.range.last, target)
    }

    private fun backportDatagen(
        script: String, file: Path, changes: MutableList<Change>, execution: RuleExecution,
    ): String? {
        if ("configureDataGeneration" !in script) return script
        val lexemes = groovyToken.findAll(script).toList()
        val tokens = lexemes.filterNot { it.value.startsWith("//") || it.value.startsWith("/*") }
        fun token(i: Int) = tokens.getOrNull(i)?.value
        val qualified = tokens.indices.any {
            token(it) == "fabricApi" && token(it - 1) == "." &&
                token(it - 2) in setOf("project", "rootProject", "this", "delegate", "owner") &&
                (token(it + 1) == "{" || token(it + 2) == "configureDataGeneration")
        }
        val alias = tokens.indices.any {
            token(it) == "fabricApi" && token(it - 1) == "=" ||
                token(it) == "fabricApi" && token(it - 2) == "project" && token(it - 3) == "="
        }
        if (qualified || alias) {
            execution.match(DATAGEN_RULE, file, 1).refuse("[AMBIGUOUS_TARGET] Qualified Fabric datagen invocation.")
            return null
        }
        val sites = tokens.indices.filter {
            token(it) == "fabricApi" && token(it - 1) != "." &&
                (token(it + 1) == "{" || token(it + 1) == "." && token(it + 2) == "configureDataGeneration")
        }
        if (sites.isEmpty()) return script
        val start = sites.first()
        val offset = tokens[start].range.first
        val line = 1 + script.take(offset).count { it == '\n' }
        fun reject(reason: String): String? {
            execution.match(DATAGEN_RULE, file, line).refuse(
                "[UNSUPPORTED_LOADER_API] Cannot preserve Fabric API data generation on Loom $TARGET_LOOM_VERSION: $reason"
            )
            return null
        }
        val block = token(start + 1) == "{"
        fun closingBrace(open: Int): Int? {
            var depth = 1
            for (i in open + 1 until tokens.size) {
                when (token(i)) {
                    "{" -> depth++
                    "}" -> if (--depth == 0) return i
                }
            }
            return null
        }
        if (sites.size != 1) return reject("multiple Fabric API blocks")
        val outer = if (block) closingBrace(start + 1) ?: return reject("unclosed Fabric API block") else null
        if (outer != null && (start + 2 until outer).none { token(it) == "configureDataGeneration" }) return script
        if (token(start + 2) != "configureDataGeneration") return reject("mixed Fabric API settings")
        val open = start + 3
        if (token(open) != "{") {
            return if (token(open) == "(" && token(open + 1) == ")" && token(open + 2) != "{") script
            else reject("unsupported invocation")
        }
        val end = closingBrace(open) ?: return reject("unclosed settings block")
        val body = tokens.subList(open + 1, end)
        if (outer != null && outer != end + 1) return reject("mixed Fabric API settings")
        if (body.none { it.value == "client" }) return script
        val last = outer ?: end
        if (tokens.indices.any { i ->
                i !in start..last && (token(i)?.trim('\'', '"')?.lowercase() in setOf("datagen", "rundatagen") ||
                    token(i) in setOf("create", "register", "maybeCreate") && token(i - 2) in setOf("tasks", "runs") &&
                        token(i + 1) == "(" && token(i + 2)?.firstOrNull() !in setOf('\'', '"'))
            }) return reject("existing or unresolved datagen run/task name")
        val prefix = tokens.take(start)
        val plugins = prefix.indices.singleOrNull { token(it) == "plugins" && token(it + 1) == "{" }
        val pluginsEnd = plugins?.let { closingBrace(it + 1) }
        val remapPlugin = plugins != null && pluginsEnd != null && pluginsEnd < start &&
            (plugins + 2 until pluginsEnd).singleOrNull { token(it) == "id" &&
                token(it + 1) in setOf("'net.fabricmc.fabric-loom-remap'", "\"net.fabricmc.fabric-loom-remap\"") &&
                token(it + 2) == "version" && token(it + 3)?.firstOrNull() in setOf('\'', '"') &&
                token(it + 4) != "apply" } != null
        val next = tokens.getOrNull(last + 1)
        if (!remapPlugin || file.fileName.toString() != "build.gradle" ||
            token(start - 1) !in setOf("}", ";") ||
            (next != null && next.value != ";" &&
                '\n' !in script.substring(tokens[last].range.last + 1, next.range.first)) ||
            script.substring(0, offset).substringAfterLast('\n').isNotBlank() ||
            prefix.count { it.value == "{" } != prefix.count { it.value == "}" } ||
            tokens.any { it.value in setOf("/", "'", "\"") } ||
            tokens.indices.any { token(it) == "fabricApi" && token(it + 1) in setOf("=", "(") }) {
            return reject("expected a single top-level Groovy datagen block owned by the Loom remap plugin")
        }
        val span = offset..tokens[last].range.last
        if (lexemes.any { it.range.first in span && it.value.startsWith("/") }) {
            return reject("comments inside settings cannot be moved safely")
        }
        val settings = mutableMapOf<String, String>()
        var i = 0
        while (i < body.size) {
            val key = body[i].value
            val value = body.getOrNull(i + 2)?.value
            if (value == null || body[i + 1].value != "=" || key in settings) {
                return reject("expected distinct literal settings")
            }
            when (key) {
                "client", "strictValidation", "addToResources" ->
                    if (value != "true" && value != "false") return reject("non-literal $key")
                "modId" -> if (!Regex("""(['"])[a-z][a-z0-9_-]{1,63}\1""").matches(value)) return reject("non-literal modId")
                else -> return reject("unsupported setting $key")
            }
            settings[key] = value
            i += 3
            if (i < body.size && body[i].value == ";") i++
            else if (i < body.size && '\n' !in script.substring(body[i - 1].range.last + 1, body[i].range.first)) {
                return reject("expected a complete literal assignment")
            }
        }

        // Loom 1.8.13's helper always inherits server (including nogui) and attaches
        // the generated directory to clean. Reproduce the 1.18 run and outputs directly.
        val parent = if (settings.getValue("client") == "true") "client" else "server"
        val replacement = buildList {
            if (settings["addToResources"] != "false") add("sourceSets.main.resources.srcDir('src/main/generated')")
            add("tasks.named('jar') { exclude('.cache/**') }")
            add("loom.runs.create('datagen') {")
            add("    inherit(project.loom.runs.getByName('$parent'))")
            add("    configName = 'Data Generation'")
            add("    property('fabric-api.datagen')")
            add("    property('fabric-api.datagen.output-dir', project.file('src/main/generated').absolutePath)")
            settings["modId"]?.let { add("    property('fabric-api.datagen.modid', $it)") }
            if (settings["strictValidation"] == "true") add("    property('fabric-api.datagen.strict-validation', 'true')")
            add("    runDir('run/datagen')")
            add("}")
            add("tasks.named('runDatagen') { outputs.dir('src/main/generated') }")
        }.joinToString(if ("\r\n" in script) "\r\n" else "\n")
        changes.add(Change(file, line, "Preserve Loom $parent data generation on Fabric 1.20.1",
            script.substring(span), replacement, Confidence.HIGH, DATAGEN_RULE))
        execution.match(DATAGEN_RULE, file, line).accept()
        return script.replaceRange(span, replacement)
    }

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1211To1201ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val pending = linkedMapOf<Path, String>()
        val execution = RuleExecution()
        val targetYarn = sdk.targetYarnVersion
        if (targetYarn == null) {
            execution.match("fabric.b1211.literal-yarn", root.resolve("build.gradle"), 1)
                .refuse("[MISSING_TARGET_SDK] Require one verified target Yarn v2 mapping artifact.")
            return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
        }
        try {
            sdk.validateSdk()
        } catch (_: IllegalArgumentException) {
            execution.match("fabric.b1211.dependency-coord", root.resolve("build.gradle"), 1)
                .refuse("[MISSING_TARGET_SDK] Unverified or ambiguous Fabric SDK identities.")
            return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
        }

        val bf = info.buildGradlePath ?: root.resolve("build.gradle")
        if (info.mappingMode == Fabric1211To1201ProjectLayout.MappingMode.AMBIGUOUS) {
            execution.match("fabric.b1211.loom-plugin", bf, 1).refuse(
                "[UNSUPPORTED_LOADER_API] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
            )
            return execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
        if (info.mappingMode == Fabric1211To1201ProjectLayout.MappingMode.OFFICIAL) {
            execution.match("fabric.b1211.loom-plugin", bf, 1).refuse(
                "[UNSUPPORTED_LOADER_API] This Yarn 1.21.1 -> 1.20.1 backport does not accept officialMojangMappings inputs."
            )
            return execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        if (sdk.sdkPair != null && listOfNotNull(info.properties["yarn_mappings"], info.properties["yarnMappings"])
                .any { it != sdk.sourceYarnVersion }) {
            execution.match(YARN_RULE, bf, 1).refuse("[AMBIGUOUS_TARGET] Yarn property disagrees with source SDK.")
            return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
        }
        val origBuildText = info.buildGradleText ?: ""
        val datagenBuild = backportDatagen(origBuildText, bf, changes, execution)
            ?: return execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))

        // 1. gradle-wrapper.properties -> Gradle 8.10.2 (pinned SHA-256)
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
            var updated = Regex("""(?m)^(distributionUrl\s*=\s*).*$""").replace(orig) { m ->
                "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
            }
            val shaRx = Regex("""(?m)^distributionSha256Sum\s*=.*$""")
            updated = if (shaRx.containsMatchIn(updated)) {
                shaRx.replace(updated, "distributionSha256Sum=$TARGET_GRADLE_SHA256")
            } else {
                val nl = if (updated.contains("\r\n")) "\r\n" else "\n"
                updated.trimEnd() + "${nl}distributionSha256Sum=$TARGET_GRADLE_SHA256$nl"
            }
            if (updated != orig) {
                changes.add(Change(wrapperProps, 1, "Switch Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for fabric-loom $TARGET_LOOM_VERSION", "gradle-wrapper.properties (1.21.1)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "fabric.b1211.gradle-wrapper"))
                execution.match("fabric.b1211.gradle-wrapper", wrapperProps, 1).accept()
                pending[wrapperProps] = updated
            }
        }

        // 2. gradle.properties -> minecraft_version=1.20.1, yarn_mappings=1.20.1+build.10, target loader/fabric_api/mod versions
        val dynamicDepModByProp = try {
            com.modporter.core.pipeline.DependencyProperties.bind(root, info.buildGradlePath,
                DEP_MOD_BY_COORD.associate { it.first to it.second.first }, DEP_MOD_BY_PROP, info.properties)
        } catch (_: IllegalArgumentException) {
            execution.match("fabric.b1211.gradle-properties", root.resolve("gradle.properties"), 1)
                .refuse("[AMBIGUOUS_TARGET] Conflicting, missing or opaque dependency property consumers.")
            return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
        }
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = propsFile.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val outLines = mutableListOf<String>()
            var changed = false
            for ((idx, line) in orig.split(Regex("""\r?\n""")).withIndex()) {
                val m = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(.+?)\s*$""").matchEntire(line)
                if (m == null) {
                    outLines.add(line)
                    continue
                }
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val sep = m.groupValues[3]
                val oldVal = m.groupValues[4]
                val newVal: String? = when (key) {
                    "minecraft_version", "minecraftVersion" -> "1.20.1"
                    "yarn_mappings", "yarnMappings" -> targetYarn
                    "loom_version", "loomVersion" -> TARGET_LOOM_VERSION
                    "java_version", "javaVersion", "target_java_version" -> if (oldVal == "21") TARGET_JAVA.toString() else null
                    else -> {
                        val modId = dynamicDepModByProp[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                execution.match("fabric.b1211.gradle-properties", propsFile, idx + 1).refuse(
                                    "[MISSING_TARGET_SDK] Missing target 1.20.1 SDK JAR for property '$key' (mod id '$modId')."
                                )
                                null
                            }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(Change(propsFile, idx + 1, "Update gradle.properties '$key' from 1.20.1 SDK lock", "$key=$oldVal", "$key=$newVal", Confidence.HIGH, "fabric.b1211.gradle-properties"))
                    execution.match("fabric.b1211.gradle-properties", propsFile, idx + 1).accept()
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (changed) pending[propsFile] = outLines.joinToString(nl)
        }

        // 3. build.gradle(.kts) -> fabric-loom 1.8.13, Java 17, target Maven coordinates
        val buildFile = info.buildGradlePath
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = origBuildText
            var updated = backportLiteralYarn(datagenBuild, buildFile, changes, execution)

            val loomGroovyRx = Regex("""id\s+(['"])(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)\1\s+version\s+(['"])[^'"]+\2""")
            val loomKtsRx = Regex("""id\s*\(\s*"(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)"\s*\)\s+version\s+"[^"]+"""")
            if (info.isKotlinDsl && loomKtsRx.containsMatchIn(updated)) {
                val before = loomKtsRx.find(updated)!!.value
                val rep = """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                if (before != rep) {
                    updated = loomKtsRx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Switch to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION for Fabric 1.20.1", before, rep, Confidence.HIGH, "fabric.b1211.loom-plugin"))
                    execution.match("fabric.b1211.loom-plugin", buildFile, 1).accept()
                }
            } else if (loomGroovyRx.containsMatchIn(updated)) {
                val before = loomGroovyRx.find(updated)!!.value
                val rep = "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                if (before != rep) {
                    updated = loomGroovyRx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Switch to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION for Fabric 1.20.1", before, rep, Confidence.HIGH, "fabric.b1211.loom-plugin"))
                    execution.match("fabric.b1211.loom-plugin", buildFile, 1).accept()
                }
            }

            for ((rx, rep) in listOf(
                Regex("""(?m)^sourceCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""(?m)^targetCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.sourceCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.targetCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""JavaLanguageVersion\.of\(\s*21\s*\)""") to "JavaLanguageVersion.of($TARGET_JAVA)",
                Regex("""options\.release\s*=\s*21\b""") to "options.release = $TARGET_JAVA",
                Regex("""options\.release\.set\(\s*21\s*\)""") to "options.release.set($TARGET_JAVA)",
                Regex("""\btargetJavaVersion\s*=\s*21\b""") to "targetJavaVersion = $TARGET_JAVA",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Set Java release to $TARGET_JAVA for Fabric 1.20.1", before.trim(), rep.trim(), Confidence.HIGH, "fabric.b1211.java-release"))
                    execution.match("fabric.b1211.java-release", buildFile, 1).accept()
                }
            }
            for ((rx, key) in listOf(
                Regex("""(?m)^([ \t]+)sourceCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "sourceCompatibility",
                Regex("""(?m)^([ \t]+)targetCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "targetCompatibility",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value.trim()
                    updated = rx.replace(updated) { m -> "${m.groupValues[1]}$key = JavaVersion.VERSION_$TARGET_JAVA" }
                    changes.add(Change(buildFile, 1, "Set Java release to $TARGET_JAVA for Fabric 1.20.1", before, "$key = JavaVersion.VERSION_$TARGET_JAVA", Confidence.HIGH, "fabric.b1211.java-release"))
                    execution.match("fabric.b1211.java-release", buildFile, 1).accept()
                }
            }

            // Hardcoded Maven coordinates
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRx = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRx.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, rep)
                            changes.add(Change(buildFile, 1, "Retarget Maven coordinate for $modId to 1.20.1", m.value, rep, Confidence.HIGH, "fabric.b1211.dependency-coord"))
                            execution.match("fabric.b1211.dependency-coord", buildFile, 1).accept()
                        }
                        continue
                    }
                    val tgt = sdk.targetModsById[modId]
                    if (tgt == null) {
                        execution.match("fabric.b1211.dependency-coord", buildFile, 1).refuse(
                            "[MISSING_TARGET_SDK] Missing target 1.20.1 SDK JAR for hardcoded dependency '${m.value}' (mod id '$modId')."
                        )
                        continue
                    }
                    val rep = "${m.groupValues[1]}$newGroupArt:${tgt.version}${m.groupValues[1]}"
                    if (rep != m.value) {
                        updated = updated.replace(m.value, rep)
                        changes.add(Change(buildFile, 1, "Update dependency coordinate for $modId from 1.20.1 SDK lock", m.value, rep, Confidence.HIGH, "fabric.b1211.dependency-coord"))
                        execution.match("fabric.b1211.dependency-coord", buildFile, 1).accept()
                    }
                }
            }

            if (updated != orig) pending[buildFile] = updated
        }

        // 4. fabric.mod.json depends: fabricloader, minecraft, java
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (deps != null) {
                var fmjChanged = false
                for ((id, sourceVersion, targetVersion) in listOf(
                    Triple("minecraft", "1.21.1", "1.20.1"),
                    Triple("java", "21", TARGET_JAVA.toString()),
                    Triple("fabricloader", "0.18.4", sdk.targetModsById.getValue("fabricloader").version),
                )) {
                    val predicate = deps[id] ?: continue
                    val raw = (predicate as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val match = raw?.let { Regex("""(>=|=|~)?(\d+(?:\.\d+)*)""").matchEntire(it) }
                    val operator = match?.groupValues?.get(1)
                    val version = match?.groupValues?.get(2)
                    val mapped = when {
                        raw == "*" -> raw
                        version == targetVersion -> raw
                        version == sourceVersion -> "$operator$targetVersion"
                        id == "fabricloader" && operator == ">=" && version != null &&
                            version.matches(Regex("""\d+\.\d+\.\d+""")) -> {
                            val requested = version.split('.').map { it.toIntOrNull() ?: Int.MAX_VALUE }
                            fun meets(pin: String): Boolean {
                                val actual = pin.split('.').map { it.toInt() }
                                val diff = actual.indices.firstOrNull { actual[it] != requested[it] }
                                return diff == null || actual[diff] > requested[diff]
                            }
                            when {
                                meets(targetVersion) -> raw
                                meets(sourceVersion) && version in listOfNotNull(info.properties["loader_version"],
                                    info.properties["loaderVersion"]) -> ">=$targetVersion"
                                else -> null
                            }
                        }
                        else -> null
                    }
                    if (mapped == null) {
                        execution.match("fabric.b1211.fabric-mod-json", fmj, 1)
                            .refuse("[NON_LOSSLESS_FEATURE] Cannot preserve the $id version predicate.")
                    } else if (mapped != raw) {
                        deps[id] = JsonPrimitive(mapped)
                        fmjChanged = true
                    }
                }
                if (fmjChanged) {
                    obj["depends"] = JsonObject(deps)
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                    changes.add(Change(fmj, 1, "Update fabric.mod.json depends (fabricloader, minecraft, java) for 1.20.1", "fabric.mod.json (1.21.1)", "fabric.mod.json (1.20.1)", Confidence.HIGH, "fabric.b1211.fabric-mod-json"))
                    execution.match("fabric.b1211.fabric-mod-json", fmj, 1).accept()
                    pending[fmj] = rendered
                }
            }
        }

        // 5. *.mixins.json compatibilityLevel -> JAVA_17
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val obj = Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat == "JAVA_21") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_17")
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(Change(cfgPath, 1, "Update mixin config compatibilityLevel from JAVA_21 to JAVA_17", "JAVA_21", "JAVA_17", Confidence.HIGH, "fabric.b1211.mixin-compat-level"))
                execution.match("fabric.b1211.mixin-compat-level", cfgPath, 1).accept()
                pending[cfgPath] = rendered
            }
        }

        // 6. pack.mcmeta -> pack_format=15 (removes supported_formats/min_format/max_format; refuses overlays)
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText()).jsonObject
            } catch (_: Exception) {
                execution.match("fabric.b1211.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid pack.mcmeta JSON: invalid input")
                continue
            }
            if ("overlays" in document) {
                execution.match("fabric.b1211.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Pack overlays have no 1.20.1 equivalent")
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                execution.match("fabric.b1211.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Missing 'pack' object in pack.mcmeta")
                continue
            }
            val basePack = pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") }
            val migrated = JsonObject(document + ("pack" to JsonObject(basePack + ("pack_format" to JsonPrimitive(15)))))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(Change(metadata, 1, "Backport pack.mcmeta pack_format to 15 for Minecraft 1.20.1", "pack.mcmeta (1.21.1)", "pack_format=15", Confidence.HIGH, "fabric.b1211.pack-mcmeta"))
                execution.match("fabric.b1211.pack-mcmeta", metadata, 1).accept()
                pending[metadata] = rendered
            }
        }

        val result = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        if (result.errorCount != 0) return result.copy(changes = emptyList(), acceptedMatches = emptyList())
        if (write) ProjectFiles.replace(root, pending.mapValues { it.value.toByteArray() })
        return result
    }
}

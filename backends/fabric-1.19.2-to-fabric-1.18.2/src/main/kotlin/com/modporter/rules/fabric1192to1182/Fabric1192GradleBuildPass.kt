package com.modporter.rules.fabric1192to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * Backports a Yarn Fabric 1.19.2 Gradle build (Java 17) to Yarn Fabric 1.18.2
 * (Gradle 8.10.2, Fabric Loom 1.8.13, Java 17), preserving user sourceSets,
 * publishing, excludes, and fail-closing on missing target SDKs or Mojang mappings.
 */
internal class Fabric1192GradleBuildPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.18.2 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.1192.gradle-wrapper",
        "fabric.1192.loom-plugin",
        "fabric.1192.java-release",
        "fabric.1192.gradle-properties",
        "fabric.1192.dependency-coord",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"
        const val TARGET_JAVA = 17

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        private val LOOM_PLUGIN_ID_RX = Regex("""^(?:net\.fabricmc\.)?fabric-loom(?:-remap)?$""")
        private val OLD_JAVA_VERSION_CONSTS = setOf(
            "VERSION_8", "VERSION_1_8", "VERSION_11", "VERSION_16",
            "VERSION_18", "VERSION_19", "VERSION_20", "VERSION_21", "VERSION_22", "VERSION_23", "VERSION_24", "VERSION_25",
        )
        private val OLD_JAVA_RELEASE_NUMS = setOf("8", "11", "16", "18", "19", "20", "21", "22", "23", "24", "25")

        private data class PluginDeclMatch(
            val pluginId: String,
            val startOffset: Int,
            val versionEndOffset: Int?,
            val line: Int,
        )

        private fun matchPluginIdDeclaration(stmt: List<Fabric1192GradleDsl.Token>): PluginDeclMatch? {
            if (stmt.isEmpty()) return null
            val t0 = stmt[0]
            if (t0.kind != Fabric1192GradleDsl.Kind.IDENT || t0.text != "id") return null
            var idx = 1
            val hasIdParen = idx < stmt.size && stmt[idx].kind == Fabric1192GradleDsl.Kind.LPAREN
            if (hasIdParen) idx++
            if (idx >= stmt.size) return null
            val idTok = stmt[idx]
            if (idTok.kind != Fabric1192GradleDsl.Kind.STRING || idTok.isMultilineString) return null
            idx++
            if (hasIdParen) {
                if (idx >= stmt.size || stmt[idx].kind != Fabric1192GradleDsl.Kind.RPAREN) return null
                idx++
            }
            if (idx >= stmt.size) {
                return PluginDeclMatch(idTok.unquoted, t0.start, null, t0.line)
            }
            // Optional '.' before 'version' (Kotlin DSL id("...").version("..."))
            if (stmt[idx].kind == Fabric1192GradleDsl.Kind.DOT) idx++
            if (idx < stmt.size && stmt[idx].kind == Fabric1192GradleDsl.Kind.IDENT && stmt[idx].text == "version") {
                idx++
                val hasVerParen = idx < stmt.size && stmt[idx].kind == Fabric1192GradleDsl.Kind.LPAREN
                if (hasVerParen) idx++
                if (idx >= stmt.size) return null
                val verTok = stmt[idx]
                if (verTok.kind != Fabric1192GradleDsl.Kind.STRING || verTok.isMultilineString) return null
                idx++
                var versionEnd = verTok.end
                if (hasVerParen) {
                    if (idx >= stmt.size || stmt[idx].kind != Fabric1192GradleDsl.Kind.RPAREN) return null
                    versionEnd = stmt[idx].end
                    idx++
                }
                // Trailing tokens in statement may only be `apply false` / `apply(false)`
                if (idx < stmt.size && !(stmt[idx].kind == Fabric1192GradleDsl.Kind.IDENT && stmt[idx].text == "apply")) {
                    return null
                }
                return PluginDeclMatch(idTok.unquoted, t0.start, versionEnd, t0.line)
            }
            if (stmt[idx].kind == Fabric1192GradleDsl.Kind.IDENT && stmt[idx].text == "apply") {
                return PluginDeclMatch(idTok.unquoted, t0.start, null, t0.line)
            }
            return null
        }

        private fun isApplyIdeaStatement(stmt: List<Fabric1192GradleDsl.Token>): Boolean {
            if (stmt.size < 4) return false
            if (stmt[0].kind != Fabric1192GradleDsl.Kind.IDENT || stmt[0].text != "apply") return false
            // Groovy: apply plugin: 'idea'
            if (stmt[1].kind == Fabric1192GradleDsl.Kind.IDENT && stmt[1].text == "plugin" &&
                stmt[2].kind == Fabric1192GradleDsl.Kind.COLON &&
                stmt[3].kind == Fabric1192GradleDsl.Kind.STRING && !stmt[3].isMultilineString && stmt[3].unquoted == "idea"
            ) return true
            // Kotlin/Groovy: apply(plugin = "idea") or apply(plugin: 'idea')
            if (stmt.size >= 6 &&
                stmt[1].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                stmt[2].kind == Fabric1192GradleDsl.Kind.IDENT && stmt[2].text == "plugin" &&
                (stmt[3].kind == Fabric1192GradleDsl.Kind.EQ || stmt[3].kind == Fabric1192GradleDsl.Kind.COLON) &&
                stmt[4].kind == Fabric1192GradleDsl.Kind.STRING && !stmt[4].isMultilineString && stmt[4].unquoted == "idea" &&
                stmt[5].kind == Fabric1192GradleDsl.Kind.RPAREN
            ) return true
            return false
        }

        private fun hasTopLevelAssignment(stmt: List<Fabric1192GradleDsl.Token>): Boolean {
            val first = stmt.firstOrNull() ?: return false
            if (first.kind == Fabric1192GradleDsl.Kind.IDENT && first.text in setOf("def", "val", "var", "final")) {
                return true
            }
            var paren = 0
            var bracket = 0
            for (t in stmt) {
                when (t.kind) {
                    Fabric1192GradleDsl.Kind.LPAREN -> paren++
                    Fabric1192GradleDsl.Kind.RPAREN -> if (paren > 0) paren--
                    Fabric1192GradleDsl.Kind.LBRACKET -> bracket++
                    Fabric1192GradleDsl.Kind.RBRACKET -> if (bracket > 0) bracket--
                    Fabric1192GradleDsl.Kind.EQ -> if (paren == 0 && bracket == 0) return true
                    else -> {}
                }
            }
            return false
        }

        private fun testConfiguration(name: String): Boolean =
            name == "classpath" || Regex("""(?:^test|Test)(?:$|[A-Z])""").containsMatchIn(name)

        // Bind declarations in script/dependency scope only. Do not scan strings in buildscript,
        // project paths, logging calls, test configurations or the trailing dependency closure.
        private fun rememberCoordinate(
            statement: List<Fabric1192GradleDsl.Token>,
            constants: MutableMap<String, String>,
        ) {
            val eq = statement.indexOfFirst { it.kind == Fabric1192GradleDsl.Kind.EQ }
            if (eq < 1) return
            val lhs = statement.take(eq)
            val key = when (lhs.first().text) {
                "val", "var", "def" -> lhs.getOrNull(1)?.text ?: return
                else -> lhs.last().text
            }
            if (lhs.size > 1 && lhs.first().text !in setOf("def", "val", "var", "String", "final", "ext")) return
            val parts = statement.drop(eq + 1).filterNot { it.text == "+" }
            val value = parts.joinToString("") { token ->
                if (token.kind == Fabric1192GradleDsl.Kind.STRING) token.unquoted else constants[token.text].orEmpty()
            }
            // Conflicting assignments cannot disprove an earlier unbound dependency.
            if ("curse.maven:" !in constants[key].orEmpty() && value.isNotEmpty()) constants[key] = value
        }

        private fun curseFileDependency(
            statement: List<Fabric1192GradleDsl.Token>,
            constants: Map<String, String>,
        ): String? {
            val tokens = statement.filterNot { it.kind == Fabric1192GradleDsl.Kind.NEWLINE }
                .takeWhile { it.kind != Fabric1192GradleDsl.Kind.LBRACE }
            var i = 0
            while (i < tokens.size) {
                val token = tokens[i++]
                if (token.kind == Fabric1192GradleDsl.Kind.STRING) {
                    val expanded = Regex("""\$\{?(?:project\.)?(\w+)\}?""").replace(token.unquoted) {
                        constants[it.groupValues[1]] ?: it.value
                    }
                    if ("curse.maven:" in expanded) return expanded
                    if (expanded == "curse.maven" && tokens.getOrNull(i - 3)?.text == "group") return "curse.maven:<map>"
                    continue
                }
                if (token.kind != Fabric1192GradleDsl.Kind.IDENT) continue
                val name = token.text
                constants[name]?.takeIf { "curse.maven:" in it }?.let { return it }
                if (testConfiguration(name) || name in setOf("println", "print", "logger", "because", "files", "fileTree")) return null
                if (name == "project" && tokens.getOrNull(i)?.text != ".") return null
                if (name == "add") {
                    if (tokens.getOrNull(i)?.text == "(") i++
                    val config = tokens.getOrNull(i++) ?: return null
                    if (config.kind == Fabric1192GradleDsl.Kind.STRING && testConfiguration(config.unquoted)) return null
                }
            }
            val literal = tokens.joinToString("") {
                if (it.kind == Fabric1192GradleDsl.Kind.STRING) it.unquoted else constants[it.text].orEmpty()
            }
            return literal.takeIf { "curse.maven:" in it }
        }

        private fun expandLineRemovalSpan(src: String, startOffset: Int, endOffset: Int): Pair<Int, Int> {
            var lineStart = startOffset
            while (lineStart > 0 && (src[lineStart - 1] == ' ' || src[lineStart - 1] == '\t')) lineStart--
            val atStartOfLine = lineStart == 0 || src[lineStart - 1] == '\n' || src[lineStart - 1] == '\r'
            var lineEnd = endOffset
            while (lineEnd < src.length && (src[lineEnd] == ' ' || src[lineEnd] == '\t')) lineEnd++
            val atEndOfLine = lineEnd == src.length || src[lineEnd] == '\n' || src[lineEnd] == '\r'
            return if (atStartOfLine && atEndOfLine) {
                if (lineEnd < src.length) {
                    if (src[lineEnd] == '\r' && lineEnd + 1 < src.length && src[lineEnd + 1] == '\n') lineEnd += 2 else lineEnd += 1
                }
                lineStart to lineEnd
            } else {
                startOffset to endOffset
            }
        }

        private val DEP_MOD_BY_COORD = listOf(
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "mezz.jei:jei-1.19.2-fabric:" to ("jei" to "mezz.jei:jei-1.18.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.18.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.guarded(projectDir, name, registeredRuleIds, "fabric.1192.loom-plugin") { executeOwned(projectDir, write) }

    private fun executeOwned(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root, sdk::readEffectiveText)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val pendingWrites = linkedMapOf<Path, String>()

        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric.1192.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[AMBIGUOUS_TARGET] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            sdk.recordRefusal()
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric.1192.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[UNSUPPORTED_LOADER_API] This Yarn Fabric backend does not accept official Mojang-mapped Fabric 1.19.2 projects."
                )
            )
            sdk.recordRefusal()
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        // 1. gradle-wrapper.properties
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = sdk.readEffectiveText(wrapperProps)
            var updated = orig
            val distRegex = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
            if (distRegex.containsMatchIn(updated)) {
                updated = distRegex.replace(updated) { m ->
                    "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
                }
            }
            val shaRegex = Regex("""(?m)^(distributionSha256Sum\s*=\s*).*$""")
            if (shaRegex.containsMatchIn(updated)) {
                updated = shaRegex.replace(updated) { m -> "${m.groupValues[1]}$TARGET_GRADLE_SHA256" }
            } else {
                val nl = if (updated.contains("\r\n")) "\r\n" else "\n"
                if (!updated.endsWith("\n")) updated += nl
                updated += "distributionSha256Sum=$TARGET_GRADLE_SHA256$nl"
            }
            if (updated != orig) {
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Pin Gradle wrapper to $TARGET_GRADLE_VERSION with verified SHA-256",
                        "gradle-wrapper.properties (1.19.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "fabric.1192.gradle-wrapper",
                    )
                )
                accepted.add("fabric.1192.gradle-wrapper")
                pendingWrites[wrapperProps.toAbsolutePath().normalize()] = updated
            }
        }

        // 2. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = sdk.readEffectiveText(propsFile)
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val updatedLines = orig.split(Regex("""\r?\n""")).toMutableList()
            var changed = false

            for (i in updatedLines.indices) {
                val line = updatedLines[i]
                val m = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(.+?)\s*$""").matchEntire(line) ?: continue
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val sep = m.groupValues[3]
                val oldVal = m.groupValues[4]

                val newVal: String? = when (key) {
                    "minecraft_version", "mc_version" -> "1.18.2"
                    "yarn_mappings", "yarn_version" -> sdk.targetYarnVersion
                    "loom_version" -> TARGET_LOOM_VERSION
                    else -> {
                        val modId = DEP_MOD_BY_PROP[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version
                                ?: run {
                                    if (sdk.sdkPair != null) {
                                        refusals.add(
                                            RuleRefusal(
                                                "fabric.1192.gradle-properties",
                                                propsFile,
                                                i + 1,
                                                "[MISSING_TARGET_SDK] Missing target 1.18.2 SDK JAR for property '$key' (mod id '$modId')."
                                            )
                                        )
                                    }
                                    null
                                }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    updatedLines[i] = "$indent$key$sep$newVal"
                    changes.add(
                        Change(
                            propsFile,
                            i + 1,
                            "Update gradle.properties '$key' from target 1.18.2 SDK lock",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            "fabric.1192.gradle-properties",
                        )
                    )
                    accepted.add("fabric.1192.gradle-properties")
                    changed = true
                }
            }
            if (changed) pendingWrites[propsFile.toAbsolutePath().normalize()] = updatedLines.joinToString(nl)
        }

        // 3. build.gradle / build.gradle.kts (comment-, string-, and brace-scope-aware Gradle DSL pass)
        val buildFile = root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle")
        if (buildFile.isRegularFile()) {
            val orig = sdk.readEffectiveText(buildFile)
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val dsl = Fabric1192GradleDsl.parse(orig, info.isKotlinDsl)
            if (dsl.unbalancedBraces) {
                refusals.add(
                    RuleRefusal(
                        "fabric.1192.loom-plugin",
                        buildFile,
                        1,
                        "[UNSUPPORTED_LOADER_API] Unbalanced braces in ${buildFile.fileName}; refusing Gradle DSL rewrite fail-closed."
                    )
                )
            } else {
                val edits = mutableListOf<Fabric1192GradleDsl.TextEdit>()
                val targetLoomDecl = if (info.isKotlinDsl) {
                    """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                } else {
                    "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                }

                // 3a. Top-level plugins { ... } block: fabric-loom pin & obsolete loom-quiltflower removal
                val topPluginsBlocks = dsl.topLevelBlocksNamed("plugins")
                var hasIdeaInPlugins = false
                for (pluginsBlock in topPluginsBlocks) {
                    for (stmtStart in dsl.directStatementStartsIn(pluginsBlock)) {
                        val stmtEnd = dsl.statementEndIdx(stmtStart)
                        val stmt = dsl.codeTokens.subList(stmtStart, stmtEnd)
                        if (stmt.isEmpty()) continue

                        if (info.isKotlinDsl && stmt.size == 1 && stmt[0].kind == Fabric1192GradleDsl.Kind.IDENT && stmt[0].text == "idea") {
                            hasIdeaInPlugins = true
                            continue
                        }
                        val decl = matchPluginIdDeclaration(stmt) ?: continue
                        if (decl.pluginId == "idea") {
                            hasIdeaInPlugins = true
                            continue
                        }
                        if (decl.versionEndOffset != null && LOOM_PLUGIN_ID_RX.matches(decl.pluginId)) {
                            val before = orig.substring(decl.startOffset, decl.versionEndOffset)
                            if (before != targetLoomDecl) {
                                edits.add(Fabric1192GradleDsl.TextEdit(decl.startOffset, decl.versionEndOffset, targetLoomDecl))
                                changes.add(Change(buildFile, decl.line, "Pin Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION", before, targetLoomDecl, Confidence.HIGH, "fabric.1192.loom-plugin"))
                                accepted.add("fabric.1192.loom-plugin")
                            }
                        } else if (decl.pluginId == "io.github.juuxel.loom-quiltflower") {
                            val stmtLastOffset = stmt.last().end
                            val before = orig.substring(decl.startOffset, stmtLastOffset).trim()
                            val (rmStart, rmEnd) = expandLineRemovalSpan(orig, decl.startOffset, stmtLastOffset)
                            edits.add(Fabric1192GradleDsl.TextEdit(rmStart, rmEnd, ""))
                            changes.add(Change(buildFile, decl.line, "Remove obsolete dev-only loom-quiltflower plugin", before, "(removed)", Confidence.HIGH, "fabric.1192.loom-plugin"))
                            accepted.add("fabric.1192.loom-plugin")
                        }
                    }
                }

                // 3b. Top-level idea { ... } block requires explicit 'idea' plugin in Loom 1.8.13
                val hasIdeaBlock = dsl.topLevelBlocksNamed("idea").isNotEmpty()
                val hasTopLevelApplyIdea = dsl.topLevelStatementStarts().any { s ->
                    isApplyIdeaStatement(dsl.codeTokens.subList(s, dsl.statementEndIdx(s)))
                }
                if (hasIdeaBlock && !hasIdeaInPlugins && !hasTopLevelApplyIdea) {
                    val ideaDecl = if (info.isKotlinDsl) "    idea$nl" else "    id 'idea'$nl"
                    val firstPlugins = topPluginsBlocks.firstOrNull()
                    if (firstPlugins != null) {
                        val afterBrace = firstPlugins.lbraceOffset + 1
                        var insPos = afterBrace
                        while (insPos < orig.length && (orig[insPos] == ' ' || orig[insPos] == '\t')) insPos++
                        val insertion = if (insPos < orig.length && (orig[insPos] == '\n' || orig[insPos] == '\r')) {
                            if (orig[insPos] == '\r' && insPos + 1 < orig.length && orig[insPos + 1] == '\n') insPos += 2 else insPos += 1
                            ideaDecl
                        } else {
                            if (info.isKotlinDsl) " idea;" else " id 'idea';"
                        }
                        edits.add(Fabric1192GradleDsl.TextEdit(insPos, insPos, insertion))
                        changes.add(Change(buildFile, dsl.codeTokens[firstPlugins.lbraceTokenIdx].line, "Apply Gradle 'idea' plugin explicitly for Loom $TARGET_LOOM_VERSION", "idea { ... }", ideaDecl.trim(), Confidence.HIGH, "fabric.1192.loom-plugin"))
                        accepted.add("fabric.1192.loom-plugin")
                    } else if (!info.isKotlinDsl) {
                        val applyLine = "apply plugin: 'idea'$nl"
                        edits.add(Fabric1192GradleDsl.TextEdit(0, 0, applyLine))
                        changes.add(Change(buildFile, 1, "Apply Gradle 'idea' plugin explicitly for Loom $TARGET_LOOM_VERSION", "idea { ... }", applyLine.trim(), Confidence.HIGH, "fabric.1192.loom-plugin"))
                        accepted.add("fabric.1192.loom-plugin")
                    }
                }

                // 3c. Java release compatibility (code tokens only, outside ext/repositories/publishing/buildscript)
                val code = dsl.codeTokens
                for (i in code.indices) {
                    if (dsl.isInsideExcludedBlock(i)) continue
                    val t0 = code[i]
                    if (t0.kind == Fabric1192GradleDsl.Kind.IDENT && t0.text == "JavaVersion" &&
                        i + 2 < code.size &&
                        code[i + 1].kind == Fabric1192GradleDsl.Kind.DOT &&
                        code[i + 2].kind == Fabric1192GradleDsl.Kind.IDENT &&
                        code[i + 2].text in OLD_JAVA_VERSION_CONSTS
                    ) {
                        val t2 = code[i + 2]
                        val before = orig.substring(t0.start, t2.end)
                        val rep = "JavaVersion.VERSION_$TARGET_JAVA"
                        edits.add(Fabric1192GradleDsl.TextEdit(t0.start, t2.end, rep))
                        changes.add(Change(buildFile, t0.line, "Ensure Java release $TARGET_JAVA for Fabric 1.18.2", before, rep, Confidence.HIGH, "fabric.1192.java-release"))
                        accepted.add("fabric.1192.java-release")
                    } else if (t0.kind == Fabric1192GradleDsl.Kind.IDENT && t0.text == "options" &&
                        i + 4 < code.size &&
                        code[i + 1].kind == Fabric1192GradleDsl.Kind.DOT &&
                        code[i + 2].kind == Fabric1192GradleDsl.Kind.IDENT && code[i + 2].text == "release" &&
                        code[i + 3].kind == Fabric1192GradleDsl.Kind.EQ &&
                        code[i + 4].kind == Fabric1192GradleDsl.Kind.NUMBER && code[i + 4].text in OLD_JAVA_RELEASE_NUMS
                    ) {
                        val t4 = code[i + 4]
                        val before = orig.substring(t0.start, t4.end)
                        val rep = "options.release = $TARGET_JAVA"
                        edits.add(Fabric1192GradleDsl.TextEdit(t0.start, t4.end, rep))
                        changes.add(Change(buildFile, t0.line, "Ensure Java release $TARGET_JAVA for Fabric 1.18.2", before, rep, Confidence.HIGH, "fabric.1192.java-release"))
                        accepted.add("fabric.1192.java-release")
                    } else if (t0.kind == Fabric1192GradleDsl.Kind.IDENT && t0.text == "options" &&
                        i + 7 < code.size &&
                        code[i + 1].kind == Fabric1192GradleDsl.Kind.DOT &&
                        code[i + 2].kind == Fabric1192GradleDsl.Kind.IDENT && code[i + 2].text == "release" &&
                        code[i + 3].kind == Fabric1192GradleDsl.Kind.DOT &&
                        code[i + 4].kind == Fabric1192GradleDsl.Kind.IDENT && code[i + 4].text == "set" &&
                        code[i + 5].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                        code[i + 6].kind == Fabric1192GradleDsl.Kind.NUMBER && code[i + 6].text in OLD_JAVA_RELEASE_NUMS &&
                        code[i + 7].kind == Fabric1192GradleDsl.Kind.RPAREN
                    ) {
                        val t7 = code[i + 7]
                        val before = orig.substring(t0.start, t7.end)
                        val rep = "options.release.set($TARGET_JAVA)"
                        edits.add(Fabric1192GradleDsl.TextEdit(t0.start, t7.end, rep))
                        changes.add(Change(buildFile, t0.line, "Ensure Java release $TARGET_JAVA for Fabric 1.18.2", before, rep, Confidence.HIGH, "fabric.1192.java-release"))
                        accepted.add("fabric.1192.java-release")
                    }
                }
                for (stmtStart in dsl.topLevelStatementStarts()) {
                    val stmtEnd = dsl.statementEndIdx(stmtStart)
                    if (stmtEnd - stmtStart < 4) continue
                    val t0 = code[stmtStart]
                    val t1 = code[stmtStart + 1]
                    val t2 = code[stmtStart + 2]
                    val t3 = code[stmtStart + 3]
                    if (t0.kind == Fabric1192GradleDsl.Kind.IDENT && t0.text in setOf("def", "val", "var") &&
                        t1.kind == Fabric1192GradleDsl.Kind.IDENT && t1.text == "targetJavaVersion" &&
                        t2.kind == Fabric1192GradleDsl.Kind.EQ &&
                        t3.kind == Fabric1192GradleDsl.Kind.NUMBER && t3.text in OLD_JAVA_RELEASE_NUMS
                    ) {
                        val before = orig.substring(t0.start, t3.end)
                        edits.add(Fabric1192GradleDsl.TextEdit(t3.start, t3.end, TARGET_JAVA.toString()))
                        changes.add(Change(buildFile, t0.line, "Pin targetJavaVersion to $TARGET_JAVA for Fabric 1.18.2", before, "${t0.text} targetJavaVersion = $TARGET_JAVA", Confidence.HIGH, "fabric.1192.java-release"))
                        accepted.add("fabric.1192.java-release")
                    }
                }

                // 3d. Dependencies strictly inside project dependencies { ... } blocks
                val yarnVer = sdk.targetYarnVersion
                val yarnCoordRx = Regex("""^net\.fabricmc:yarn:1\.19\.2\+build\.\d+(:v2)?$""")
                val scriptConstants = info.properties.toMutableMap()
                for (block in dsl.topLevelBlocksNamed("ext")) {
                    for (start in dsl.directStatementStartsIn(block)) {
                        rememberCoordinate(code.subList(start, dsl.statementEndIdx(start)), scriptConstants)
                    }
                }
                for (start in dsl.topLevelStatementStarts()) {
                    rememberCoordinate(code.subList(start, dsl.statementEndIdx(start)), scriptConstants)
                }
                for (depBlock in dsl.projectDependencyBlocks()) {
                    val constants = scriptConstants.toMutableMap()
                    for (stmtStart in dsl.directStatementStartsIn(depBlock)) {
                        val stmtEnd = dsl.statementEndIdx(stmtStart)
                        val stmt = code.subList(stmtStart, stmtEnd)
                        if (stmt.isEmpty()) continue
                        if (hasTopLevelAssignment(stmt)) {
                            rememberCoordinate(stmt, constants)
                            continue
                        }
                        val callee = stmt.first().text
                        val configuration = if (callee == "add") {
                            val argument = stmt.drop(1).firstOrNull { it.kind == Fabric1192GradleDsl.Kind.IDENT ||
                                it.kind == Fabric1192GradleDsl.Kind.STRING }
                            if (argument?.kind == Fabric1192GradleDsl.Kind.STRING) argument.unquoted
                            else argument?.let { constants[it.text] }.orEmpty()
                        } else callee
                        if (testConfiguration(configuration)) continue
                        val curseFile = curseFileDependency(stmt, constants)
                        if (curseFile != null) {
                            refusals.add(RuleRefusal(
                                "fabric.1192.dependency-coord", buildFile, stmt.first().line,
                                "[MISSING_TARGET_SDK] No verified Fabric 1.18.2 project/file binding for " +
                                    "CurseMaven dependency '$curseFile'. Verify or port the required dependency first."
                            ))
                            continue
                        }

                        for (k in stmt.indices) {
                            val tok = stmt[k]
                            // fabricApi.module('fabric-command-api-v2', ...) / ('fabric-loot-api-v2', ...)
                            if (tok.kind == Fabric1192GradleDsl.Kind.IDENT && tok.text == "fabricApi" &&
                                k + 4 < stmt.size &&
                                stmt[k + 1].kind == Fabric1192GradleDsl.Kind.DOT &&
                                stmt[k + 2].kind == Fabric1192GradleDsl.Kind.IDENT && stmt[k + 2].text == "module" &&
                                stmt[k + 3].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                                stmt[k + 4].kind == Fabric1192GradleDsl.Kind.STRING && !stmt[k + 4].isMultilineString
                            ) {
                                val modTok = stmt[k + 4]
                                when (modTok.unquoted) {
                                    "fabric-command-api-v2" -> {
                                        val rep = "${modTok.quote}fabric-command-api-v1${modTok.quote}"
                                        edits.add(Fabric1192GradleDsl.TextEdit(modTok.start, modTok.end, rep))
                                        changes.add(Change(buildFile, modTok.line, "Backport split Fabric API module fabric-command-api-v2 to fabric-command-api-v1", modTok.text, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                                        accepted.add("fabric.1192.dependency-coord")
                                    }
                                    "fabric-loot-api-v2" -> {
                                        refusals.add(
                                            RuleRefusal(
                                                "fabric.1192.dependency-coord",
                                                buildFile,
                                                modTok.line,
                                                "[NON_LOSSLESS_FEATURE] Split Fabric API module 'fabric-loot-api-v2' does not exist in Fabric API 1.18.2."
                                            )
                                        )
                                    }
                                }
                                continue
                            }

                            if (tok.kind != Fabric1192GradleDsl.Kind.STRING || tok.isMultilineString) continue
                            val unq = tok.unquoted
                            var matchedCoord = false
                            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                                if (!unq.startsWith(oldPrefix)) continue
                                matchedCoord = true
                                val (modId, newGroupArt) = modPair
                                val oldVer = unq.removePrefix(oldPrefix)
                                if (oldVer.startsWith("\${")) {
                                    if (newGroupArt != oldPrefix.removeSuffix(":")) {
                                        val rep = "${tok.quote}$newGroupArt:$oldVer${tok.quote}"
                                        edits.add(Fabric1192GradleDsl.TextEdit(tok.start, tok.end, rep))
                                        changes.add(Change(buildFile, tok.line, "Retarget Maven artifact coordinate for $modId to 1.18.2", tok.text, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                                        accepted.add("fabric.1192.dependency-coord")
                                    }
                                    break
                                }
                                val targetMod = sdk.targetModsById[modId]
                                if (targetMod == null) {
                                    if (sdk.sdkPair != null) {
                                        refusals.add(RuleRefusal("fabric.1192.dependency-coord", buildFile, tok.line, "[MISSING_TARGET_SDK] Missing target 1.18.2 SDK JAR for dependency coordinate '$oldPrefix$oldVer' (mod id '$modId')."))
                                    }
                                    break
                                }
                                val rep = "${tok.quote}$newGroupArt:${targetMod.version}${tok.quote}"
                                if (rep != tok.text) {
                                    edits.add(Fabric1192GradleDsl.TextEdit(tok.start, tok.end, rep))
                                    changes.add(Change(buildFile, tok.line, "Update hardcoded dependency coordinate for $modId from target 1.18.2 SDK lock", tok.text, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                                    accepted.add("fabric.1192.dependency-coord")
                                }
                                break
                            }
                            if (matchedCoord) continue

                            if (unq == "com.mojang:minecraft:1.19.2") {
                                val rep = "${tok.quote}com.mojang:minecraft:1.18.2${tok.quote}"
                                edits.add(Fabric1192GradleDsl.TextEdit(tok.start, tok.end, rep))
                                changes.add(Change(buildFile, tok.line, "Update hardcoded Minecraft dependency to 1.18.2", tok.text, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                                accepted.add("fabric.1192.dependency-coord")
                            } else if (yarnVer != null) {
                                val ym = yarnCoordRx.matchEntire(unq)
                                if (ym != null) {
                                    val v2 = ym.groupValues[1]
                                    val rep = "${tok.quote}net.fabricmc:yarn:$yarnVer$v2${tok.quote}"
                                    edits.add(Fabric1192GradleDsl.TextEdit(tok.start, tok.end, rep))
                                    changes.add(Change(buildFile, tok.line, "Update hardcoded Yarn mappings coordinate to $yarnVer", tok.text, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                                    accepted.add("fabric.1192.dependency-coord")
                                }
                            }
                        }
                    }
                }

                // 3e. Deprecated Jar.classifier -> archiveClassifier strictly inside archive task blocks
                for (archBlock in dsl.archiveTaskBlocks()) {
                    for (stmtStart in dsl.directStatementStartsIn(archBlock)) {
                        val stmtEnd = dsl.statementEndIdx(stmtStart)
                        if (stmtEnd - stmtStart < 2) continue
                        val t0 = code[stmtStart]
                        val t1 = code[stmtStart + 1]
                        if (t0.kind == Fabric1192GradleDsl.Kind.IDENT && t0.text == "classifier" && t1.kind == Fabric1192GradleDsl.Kind.EQ) {
                            edits.add(Fabric1192GradleDsl.TextEdit(t0.start, t0.end, "archiveClassifier"))
                            val linePreview = orig.substring(t0.start, code[stmtEnd - 1].end).trim()
                            changes.add(Change(buildFile, t0.line, "Update Gradle 7 removed Jar.classifier property to archiveClassifier for Gradle $TARGET_GRADLE_VERSION", linePreview, linePreview.replaceFirst("classifier", "archiveClassifier"), Confidence.HIGH, "fabric.1192.gradle-wrapper"))
                            accepted.add("fabric.1192.gradle-wrapper")
                        }
                    }
                }

                val updated = Fabric1192GradleDsl.applyEdits(orig, edits)
                if (Fabric1192GradleDsl.parse(updated, info.isKotlinDsl).unbalancedBraces) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.1192.loom-plugin",
                            buildFile,
                            1,
                            "[UNSUPPORTED_LOADER_API] Rewritten ${buildFile.fileName} failed Gradle DSL balance check; refusing fail-closed."
                        )
                    )
                } else if (updated != orig) {
                    pendingWrites[buildFile.toAbsolutePath().normalize()] = updated
                }
            }
        }

        if (refusals.isNotEmpty()) {
            sdk.recordRefusal()
        } else if (!sdk.hasPriorRefusal) {
            for ((p, content) in pendingWrites) sdk.stageWrite(p, content)
            if (write && !sdk.deferFlush) sdk.flushStagedWrites()
        }

        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}

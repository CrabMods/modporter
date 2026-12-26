package com.modporter.rules.fabric1192to1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates a Yarn Fabric 1.19.2 Gradle build (Groovy or Kotlin DSL) to Yarn Fabric 1.20.1
 * (Gradle 8.10.2, fabric-loom 1.8.13, Java 17), preserving layout, sourceSets,
 * publishing, nested includes, excludes, and optional compileOnly integrations.
 */
internal class Fabric1192GradleBuildPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.20.1 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric1192.gradle-wrapper",
        "fabric1192.loom-plugin",
        "fabric1192.gradle-properties",
        "fabric1192.dependency-coord",
        "fabric1192.gradle-8-compat",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "mod_menu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "clothconfig_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
            "architectury_version" to "architectury",
            "arch_version" to "architectury",
            "reach_entity_attributes_version" to "reach-entity-attributes",
            "trinkets_version" to "trinkets",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-1.19.2-fabric:" to ("jei" to "mezz.jei:jei-1.20.1-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "me.shedaniel:RoughlyEnoughItems-api-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-api-fabric"),
            "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric"),
            "dev.architectury:architectury-fabric:" to ("architectury" to "dev.architectury:architectury-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "me.lucko:fabric-permissions-api:" to ("fabric-permissions-api-v0" to "me.lucko:fabric-permissions-api"),
            "com.jamieswhiteshirt:reach-entity-attributes:" to ("reach-entity-attributes" to "com.jamieswhiteshirt:reach-entity-attributes"),
            "eu.pb4:sgui:" to ("sgui" to "eu.pb4:sgui"),
            "eu.pb4:player-data-api:" to ("player-data-api" to "eu.pb4:player-data-api"),
            "fr.catcore:server-translations-api:" to ("server_translations_api" to "xyz.nucleoid:server-translations-api"),
            "xyz.nucleoid:server-translations-api:" to ("server_translations_api" to "xyz.nucleoid:server-translations-api"),
            "eu.pb4:placeholder-api:" to ("placeholder-api" to "eu.pb4:placeholder-api"),
            "eu.pb4:hologram-api:" to ("hologram-api" to "eu.pb4:hologram-api"),
            "dev.emi:trinkets:" to ("trinkets" to "dev.emi:trinkets"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        if (sdk.stageAcrossPasses) sdk.beginPipelineRun(root)
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()
        val passWrites = linkedMapOf<Path, String>()

        val buildFile = info.buildGradleFile ?: root.resolve("build.gradle")
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    buildFile,
                    1,
                    "[AMBIGUOUS_TARGET] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            if (sdk.stageAcrossPasses) sdk.recordRefusals(root, refusals.size)
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    buildFile,
                    1,
                    "[UNSUPPORTED_LOADER_API] This Yarn Fabric 1.19.2 -> 1.20.1 backend does not accept official Mojang-mapped projects."
                )
            )
            if (sdk.stageAcrossPasses) sdk.recordRefusals(root, refusals.size)
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val parsedSettings = info.settingsGradleFile
            ?.takeIf { it.isRegularFile() }
            ?.let { Fabric1192GradleDslScanner.parse(it.readText(), it.fileName.toString().endsWith(".kts")) }
        val parsedBuild = info.buildGradleFile
            ?.takeIf { it.isRegularFile() }
            ?.let { Fabric1192GradleDslScanner.parse(it.readText(), it.fileName.toString().endsWith(".kts")) }
        val parsedScripts = listOfNotNull(parsedBuild, parsedSettings)

        // Discover dependency property mappings directly from `dependencies { ... }` coordinates
        // (e.g. `"eu.pb4:sgui:${project.sgui_version}"` -> `sgui_version` -> `sgui`).
        val discoveredPropMods = discoverCoordPropertyMods(parsedScripts)
        val minecraftVersionProps = discoverMinecraftVersionProps(info.fabricModJson, parsedScripts)

        // 1. gradle-wrapper.properties
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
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
                        "fabric1192.gradle-wrapper",
                    )
                )
                accepted.add("fabric1192.gradle-wrapper")
                passWrites[wrapperProps.toAbsolutePath().normalize()] = updated
            }
        }

        // 2. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = propsFile.readText()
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
                    "minecraft_version", "mc_version" -> "1.20.1"
                    "yarn_mappings", "yarn_version" -> sdk.targetYarnVersion
                    "loom_version" -> if (isPropertyReferenced("loom_version", parsedScripts)) TARGET_LOOM_VERSION else null
                    else -> {
                        if (key in minecraftVersionProps && "1.19" in oldVal && "1.20" !in oldVal) {
                            if (oldVal.trim() == "1.19.2") "1.20.1" else ">=1.20.1 <1.21"
                        } else {
                            val candidateMods = linkedSetOf<String>()
                            DEP_MOD_BY_PROP[key]?.let { modId ->
                                if (isPropertyReferenced(key, parsedScripts)) candidateMods.add(modId)
                            }
                            discoveredPropMods[key]?.let { candidateMods.addAll(it) }
                            when {
                                candidateMods.size > 1 -> {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric1192.gradle-properties",
                                            propsFile,
                                            i + 1,
                                            "[AMBIGUOUS_TARGET] Gradle property '$key' is shared across multiple distinct dependency mods: ${candidateMods.joinToString()}."
                                        )
                                    )
                                    null
                                }
                                candidateMods.size == 1 -> {
                                    val modId = candidateMods.single()
                                    sdk.targetModsById[modId]?.version ?: run {
                                        if (sdk.sdkPair != null) {
                                            refusals.add(
                                                RuleRefusal(
                                                    "fabric1192.gradle-properties",
                                                    propsFile,
                                                    i + 1,
                                                    "[MISSING_TARGET_SDK] Missing target SDK JAR for referenced property '$key' (mod id '$modId')."
                                                )
                                            )
                                        }
                                        null
                                    }
                                }
                                else -> null
                            }
                        }
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    updatedLines[i] = "$indent$key$sep$newVal"
                    changes.add(
                        Change(
                            propsFile,
                            i + 1,
                            "Update gradle.properties '$key' from target SDK lock",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            "fabric1192.gradle-properties",
                        )
                    )
                    accepted.add("fabric1192.gradle-properties")
                    changed = true
                }
            }
            if (changed) {
                passWrites[propsFile.toAbsolutePath().normalize()] = updatedLines.joinToString(nl)
            }
        }

        // 3. settings.gradle / settings.gradle.kts
        val settingsFile = info.settingsGradleFile
        if (settingsFile != null && parsedSettings != null) {
            val updated = rewriteGradleScript(parsedSettings, settingsFile, includeBuildRules = false, changes, refusals, accepted)
            if (updated != parsedSettings.text) {
                passWrites[settingsFile.toAbsolutePath().normalize()] = updated
            }
        }

        // 4. build.gradle / build.gradle.kts
        val buildGradleFile = info.buildGradleFile
        if (buildGradleFile != null && parsedBuild != null) {
            val updated = rewriteGradleScript(parsedBuild, buildGradleFile, includeBuildRules = true, changes, refusals, accepted)
            if (updated != parsedBuild.text) {
                passWrites[buildGradleFile.toAbsolutePath().normalize()] = updated
                notes.add(ReportNote("Build", "Preserved sourceSets, publishing, LICENSE, excludes, and nested include declarations."))
            }
        }

        if (sdk.stageAcrossPasses) {
            if (passWrites.isNotEmpty()) sdk.stageWrites(root, passWrites)
            if (refusals.isNotEmpty()) sdk.recordRefusals(root, refusals.size)
        } else if (write && refusals.isEmpty()) {
            for ((target, content) in passWrites) {
                target.parent?.let { Files.createDirectories(it) }
                target.writeText(content)
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun isPropertyReferenced(key: String, scripts: List<Fabric1192GradleDslScanner.ParsedScript>): Boolean {
        if (scripts.isEmpty()) return true
        val rx = Regex("""\b${Regex.escape(key)}\b""")
        return scripts.any { parsed ->
            parsed.tokens.any { tok ->
                when (tok.kind) {
                    Fabric1192GradleDslScanner.TokenKind.IDENT -> tok.text == key
                    Fabric1192GradleDslScanner.TokenKind.STRING -> rx.containsMatchIn(tok.text)
                    else -> false
                }
            }
        }
    }

    private fun extractPropertyNameFromVersionPlaceholder(oldVer: String): String? {
        val patterns = listOf(
            Regex("""^\$\{\s*(?:project\.|rootProject\.|settings\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\}$"""),
            Regex("""^\$\{\s*(?:project\.|rootProject\.|settings\.)?(?:property|findProperty)\(\s*["']([A-Za-z_][A-Za-z0-9_]*)["']\s*\)\s*\}$"""),
            Regex("""^\$\{\s*(?:project|rootProject|settings)\[\s*["']([A-Za-z_][A-Za-z0-9_]*)["']\s*\]\s*\}$"""),
            Regex("""^\$(?:project\.)?([A-Za-z_][A-Za-z0-9_]*)$"""),
        )
        for (p in patterns) {
            val m = p.matchEntire(oldVer.trim())
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    private fun discoverCoordPropertyMods(
        scripts: List<Fabric1192GradleDslScanner.ParsedScript>,
    ): Map<String, Set<String>> {
        val out = linkedMapOf<String, MutableSet<String>>()
        for (parsed in scripts) {
            for (strTok in dependencyStringTokens(parsed)) {
                val raw = strTok.unquotedString() ?: continue
                for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                    if (!raw.startsWith(oldPrefix)) continue
                    val oldVer = raw.removePrefix(oldPrefix)
                    val propName = extractPropertyNameFromVersionPlaceholder(oldVer) ?: continue
                    out.getOrPut(propName) { linkedSetOf() }.add(modPair.first)
                }
            }
        }
        return out
    }

    private fun discoverMinecraftVersionProps(
        fmj: Path?,
        scripts: List<Fabric1192GradleDslScanner.ParsedScript>,
    ): Set<String> {
        if (fmj == null || !fmj.isRegularFile()) return emptySet()
        val obj = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }.getOrNull() ?: return emptySet()
        val depends = obj["depends"] as? JsonObject ?: return emptySet()
        val mcVal = (depends["minecraft"] as? JsonPrimitive)?.content ?: return emptySet()
        val m = Regex("""^\$\{([A-Za-z_][A-Za-z0-9_]*)\}$""").matchEntire(mcVal.trim()) ?: return emptySet()
        val key = m.groupValues[1]
        return if (isPropertyReferenced(key, scripts)) setOf(key) else emptySet()
    }

    private fun dependencyStringTokens(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
    ): List<Fabric1192GradleDslScanner.Token> {
        val out = mutableListOf<Fabric1192GradleDslScanner.Token>()
        for (block in parsed.allBlocks) {
            if (block.primaryName != "dependencies") continue
            for (stmt in block.directStatements) {
                for (tok in stmt) {
                    if (tok.kind == Fabric1192GradleDslScanner.TokenKind.STRING) out.add(tok)
                }
            }
            for (child in block.children) {
                for (tok in child.headerTokens) {
                    if (tok.kind == Fabric1192GradleDslScanner.TokenKind.STRING) out.add(tok)
                }
            }
        }
        return out
    }

    private fun rewriteGradleScript(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
        file: Path,
        includeBuildRules: Boolean,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ): String {
        val edits = mutableListOf<Fabric1192GradleDslScanner.TextEdit>()
        collectLoomPluginEdits(parsed, file, edits, changes, accepted)
        collectPerScopeJcenterEdits(parsed, file, edits, changes, refusals, accepted)
        if (includeBuildRules) {
            collectRelease16Edits(parsed, file, edits, changes, accepted)
            collectArchiveClassifierEdits(parsed, file, edits, changes, accepted)
            collectDependencyCoordEdits(parsed, file, edits, changes, refusals, accepted)
            collectRetiredRepoEdits(parsed, file, edits, changes, accepted)
        }
        return Fabric1192GradleDslScanner.applyEdits(parsed.text, edits)
    }

    /**
     * Rewrites `id 'fabric-loom' version '...'` / `id("fabric-loom") version "..."` ONLY when
     * declared as a real statement directly inside top-level `plugins { ... }` or
     * `pluginManagement { plugins { ... } }` (never inside comments, strings, or assignments).
     */
    private fun collectLoomPluginEdits(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
        file: Path,
        edits: MutableList<Fabric1192GradleDslScanner.TextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val replacement = if (parsed.isKts) {
            """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
        } else {
            "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
        }
        for (block in parsed.allBlocks) {
            if (block.primaryName != "plugins") continue
            val validParent = block.parent == null || block.parent.primaryName == "pluginManagement"
            if (!validParent) continue
            for (stmt in block.directStatements) {
                val span = matchLoomPluginDeclaration(stmt) ?: continue
                val before = parsed.text.substring(span.first, span.second)
                if (before == replacement) continue
                edits.add(Fabric1192GradleDslScanner.TextEdit(span.first, span.second, replacement))
                changes.add(
                    Change(
                        file,
                        parsed.lineOf(span.first),
                        "Update Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                        before,
                        replacement,
                        Confidence.HIGH,
                        "fabric1192.loom-plugin",
                    )
                )
                accepted.add("fabric1192.loom-plugin")
            }
        }
    }

    private fun matchLoomPluginDeclaration(stmt: List<Fabric1192GradleDslScanner.Token>): Pair<Int, Int>? {
        if (stmt.size < 4) return null
        var idx = 0
        if (stmt[idx].kind != Fabric1192GradleDslScanner.TokenKind.IDENT || stmt[idx].text != "id") return null
        val startOffset = stmt[idx].start
        idx++

        val idHasParen = idx < stmt.size && stmt[idx].text == "("
        if (idHasParen) idx++
        if (idx >= stmt.size || stmt[idx].unquotedString() != TARGET_LOOM_PLUGIN) return null
        idx++
        if (idHasParen) {
            if (idx >= stmt.size || stmt[idx].text != ")") return null
            idx++
        }

        if (idx < stmt.size && stmt[idx].text == ".") idx++
        if (idx >= stmt.size || stmt[idx].kind != Fabric1192GradleDslScanner.TokenKind.IDENT || stmt[idx].text != "version") return null
        idx++

        val verHasParen = idx < stmt.size && stmt[idx].text == "("
        if (verHasParen) idx++
        // Only rewrite explicit string-literal Loom versions (property references like `settings["loom_version"]` stay via gradle.properties)
        if (idx >= stmt.size || stmt[idx].kind != Fabric1192GradleDslScanner.TokenKind.STRING) return null
        var endOffset = stmt[idx].end
        idx++
        if (verHasParen) {
            if (idx >= stmt.size || stmt[idx].text != ")") return null
            endOffset = stmt[idx].end
            idx++
        }

        // Allow optional trailing `apply false` / `apply(false)` / `.apply(false)` without touching it
        if (idx < stmt.size) {
            var rem = idx
            if (stmt[rem].text == ".") rem++
            if (rem >= stmt.size || stmt[rem].kind != Fabric1192GradleDslScanner.TokenKind.IDENT || stmt[rem].text != "apply") {
                return null
            }
        }
        return startOffset to endOffset
    }

    /**
     * Migrates removed Gradle 8 `jcenter()` independently per `repositories { ... }` block scope
     * (never conflating `buildscript.repositories`, `pluginManagement.repositories`,
     * `dependencyResolutionManagement.repositories`, or project `repositories`).
     */
    private fun collectPerScopeJcenterEdits(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
        file: Path,
        edits: MutableList<Fabric1192GradleDslScanner.TextEdit>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        for (block in parsed.allBlocks) {
            if (block.primaryName != "repositories") continue
            if (block.parent?.primaryName == "publishing") continue

            // Fail closed on custom `jcenter { ... }` configuration closures inside a repositories block
            for (child in block.children) {
                if (child.primaryName == "jcenter") {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.gradle-8-compat",
                            file,
                            parsed.lineOf(child.headerStart),
                            "[NON_LOSSLESS_FEATURE] Custom jcenter { ... } configuration closure cannot be losslessly replaced with mavenCentral()."
                        )
                    )
                }
            }

            var hasMavenCentralInThisScope =
                block.directStatements.any { Fabric1192GradleDslScanner.isZeroArgCall(it, "mavenCentral") } ||
                    block.children.any { it.primaryName == "mavenCentral" }

            for (stmt in block.directStatements) {
                if (!Fabric1192GradleDslScanner.isZeroArgCall(stmt, "jcenter")) continue
                val line = parsed.lineOf(stmt.first().start)
                if (hasMavenCentralInThisScope) {
                    val (rmStart, rmEnd) = Fabric1192GradleDslScanner.removalRangeForStatement(parsed.text, stmt)
                    edits.add(Fabric1192GradleDslScanner.TextEdit(rmStart, rmEnd, ""))
                    changes.add(
                        Change(
                            file,
                            line,
                            "Remove redundant Gradle 8 jcenter() repository declaration (mavenCentral() already present in same repositories scope)",
                            "jcenter()",
                            "(removed; mavenCentral() present in same scope)",
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                } else {
                    edits.add(Fabric1192GradleDslScanner.TextEdit(stmt.first().start, stmt.last().end, "mavenCentral()"))
                    hasMavenCentralInThisScope = true
                    changes.add(
                        Change(
                            file,
                            line,
                            "Replace removed Gradle 8 jcenter() repository declaration with mavenCentral()",
                            "jcenter()",
                            "mavenCentral()",
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                }
                accepted.add("fabric1192.gradle-8-compat")
            }
        }
    }

    /**
     * Rewrites `options.release = 16` / `options.release.set(16)` -> `17` strictly on code tokens
     * (never inside comments or string literals).
     */
    private fun collectRelease16Edits(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
        file: Path,
        edits: MutableList<Fabric1192GradleDslScanner.TextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val codeTokens = parsed.tokens.filter {
            it.kind != Fabric1192GradleDslScanner.TokenKind.COMMENT &&
                it.kind != Fabric1192GradleDslScanner.TokenKind.NEWLINE
        }
        var i = 0
        while (i + 4 < codeTokens.size) {
            if (codeTokens[i].kind == Fabric1192GradleDslScanner.TokenKind.IDENT && codeTokens[i].text == "options" &&
                codeTokens[i + 1].text == "." &&
                codeTokens[i + 2].kind == Fabric1192GradleDslScanner.TokenKind.IDENT && codeTokens[i + 2].text == "release"
            ) {
                if (codeTokens[i + 3].text == "=" &&
                    codeTokens[i + 4].kind == Fabric1192GradleDslScanner.TokenKind.NUMBER && codeTokens[i + 4].text == "16"
                ) {
                    val numTok = codeTokens[i + 4]
                    val before = parsed.text.substring(codeTokens[i].start, numTok.end)
                    edits.add(Fabric1192GradleDslScanner.TextEdit(numTok.start, numTok.end, "17"))
                    changes.add(
                        Change(
                            file,
                            parsed.lineOf(numTok.start),
                            "Update JavaCompile options.release from 16 to 17 for Minecraft 1.20.1",
                            before,
                            before.dropLast(2) + "17",
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                    accepted.add("fabric1192.gradle-8-compat")
                    i += 5
                    continue
                }
                if (i + 7 < codeTokens.size &&
                    codeTokens[i + 3].text == "." &&
                    codeTokens[i + 4].kind == Fabric1192GradleDslScanner.TokenKind.IDENT && codeTokens[i + 4].text == "set" &&
                    codeTokens[i + 5].text == "(" &&
                    codeTokens[i + 6].kind == Fabric1192GradleDslScanner.TokenKind.NUMBER && codeTokens[i + 6].text == "16" &&
                    codeTokens[i + 7].text == ")"
                ) {
                    val numTok = codeTokens[i + 6]
                    val before = parsed.text.substring(codeTokens[i].start, codeTokens[i + 7].end)
                    edits.add(Fabric1192GradleDslScanner.TextEdit(numTok.start, numTok.end, "17"))
                    changes.add(
                        Change(
                            file,
                            parsed.lineOf(numTok.start),
                            "Update JavaCompile options.release from 16 to 17 for Minecraft 1.20.1",
                            before,
                            before.replace("16", "17"),
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                    accepted.add("fabric1192.gradle-8-compat")
                    i += 8
                    continue
                }
            }
            i++
        }
    }

    /**
     * Rewrites removed Gradle 8 `classifier = ...` -> `archiveClassifier.set(...)` ONLY directly
     * inside proven archive task blocks (`jar`, `sourcesJar`, `shadowJar`, `remapJar`,
     * `tasks.withType(Jar)`, `task foo(type: Jar)`, etc.) — never inside `ext { ... }`,
     * `publishing { ... }`, comments, or strings.
     */
    private fun collectArchiveClassifierEdits(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
        file: Path,
        edits: MutableList<Fabric1192GradleDslScanner.TextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        for (block in parsed.allBlocks) {
            if (!Fabric1192GradleDslScanner.isArchiveTaskBlock(block)) continue
            for (stmt in block.directStatements) {
                if (stmt.size < 3) continue
                if (stmt[0].kind != Fabric1192GradleDslScanner.TokenKind.IDENT || stmt[0].text != "classifier") continue
                if (stmt[1].kind != Fabric1192GradleDslScanner.TokenKind.SYMBOL || stmt[1].text != "=") continue
                val rhsStart = stmt[2].start
                val rhsEnd = stmt.last().end
                val rhsText = parsed.text.substring(rhsStart, rhsEnd)
                val stmtStart = stmt[0].start
                val before = parsed.text.substring(stmtStart, rhsEnd)
                val replacement = "archiveClassifier.set($rhsText)"
                edits.add(Fabric1192GradleDslScanner.TextEdit(stmtStart, rhsEnd, replacement))
                changes.add(
                    Change(
                        file,
                        parsed.lineOf(stmtStart),
                        "Migrate removed Gradle archive task classifier property to archiveClassifier.set(...)",
                        before,
                        replacement,
                        Confidence.HIGH,
                        "fabric1192.gradle-8-compat",
                    )
                )
                accepted.add("fabric1192.gradle-8-compat")
            }
        }
    }

    private fun collectDependencyCoordEdits(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
        file: Path,
        edits: MutableList<Fabric1192GradleDslScanner.TextEdit>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        for (strTok in dependencyStringTokens(parsed)) {
            val raw = strTok.unquotedString() ?: continue
            val quote = when {
                strTok.text.startsWith("\"\"\"") -> "\"\"\""
                strTok.text.startsWith("'''") -> "'''"
                else -> strTok.text.first().toString()
            }
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                if (!raw.startsWith(oldPrefix)) continue
                val (modId, newGroupArt) = modPair
                val oldVer = raw.removePrefix(oldPrefix)
                val line = parsed.lineOf(strTok.start)
                if (oldVer.startsWith("\${") || oldVer.startsWith("$")) {
                    if (newGroupArt != oldPrefix.removeSuffix(":")) {
                        val replacement = "$quote$newGroupArt:$oldVer$quote"
                        edits.add(Fabric1192GradleDslScanner.TextEdit(strTok.start, strTok.end, replacement))
                        changes.add(
                            Change(
                                file,
                                line,
                                "Retarget Maven artifact coordinate for $modId to 1.20.1",
                                strTok.text,
                                replacement,
                                Confidence.HIGH,
                                "fabric1192.dependency-coord",
                            )
                        )
                        accepted.add("fabric1192.dependency-coord")
                    }
                    break
                }
                val targetMod = sdk.targetModsById[modId]
                if (targetMod == null) {
                    if (sdk.sdkPair != null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.dependency-coord",
                                file,
                                line,
                                "[MISSING_TARGET_SDK] Missing target SDK JAR for dependency coordinate '$oldPrefix$oldVer' (mod id '$modId')."
                            )
                        )
                    }
                    break
                }
                val replacement = "$quote$newGroupArt:${targetMod.version}$quote"
                if (replacement != strTok.text) {
                    edits.add(Fabric1192GradleDslScanner.TextEdit(strTok.start, strTok.end, replacement))
                    changes.add(
                        Change(
                            file,
                            line,
                            "Update hardcoded dependency coordinate for $modId from target SDK lock",
                            strTok.text,
                            replacement,
                            Confidence.HIGH,
                            "fabric1192.dependency-coord",
                        )
                    )
                    accepted.add("fabric1192.dependency-coord")
                }
                break
            }
        }
    }

    private fun collectRetiredRepoEdits(
        parsed: Fabric1192GradleDslScanner.ParsedScript,
        file: Path,
        edits: MutableList<Fabric1192GradleDslScanner.TextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val retiredRepos = listOf(
            "https://ladysnake.jfrog.io/artifactory/mods" to "https://maven.ladysnake.org/releases",
        )
        val seen = hashSetOf<Int>()
        for (block in parsed.allBlocks) {
            if (block.primaryName != "repositories" && !block.hasAncestorNamed("repositories")) continue
            for (tok in parsed.tokensInRange(block.openBrace, block.closeBrace)) {
                if (tok.kind != Fabric1192GradleDslScanner.TokenKind.STRING) continue
                if (!seen.add(tok.start)) continue
                for ((oldUrl, newUrl) in retiredRepos) {
                    if (oldUrl in tok.text) {
                        val replacement = tok.text.replace(oldUrl, newUrl)
                        edits.add(Fabric1192GradleDslScanner.TextEdit(tok.start, tok.end, replacement))
                        changes.add(
                            Change(
                                file,
                                parsed.lineOf(tok.start),
                                "Update retired Maven repository URL $oldUrl -> $newUrl",
                                oldUrl,
                                newUrl,
                                Confidence.HIGH,
                                "fabric1192.dependency-coord",
                            )
                        )
                        accepted.add("fabric1192.dependency-coord")
                        break
                    }
                }
            }
        }
    }
}

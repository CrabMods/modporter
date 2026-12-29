package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Migrates a Yarn Fabric 1.18.2 Gradle build (Java 17) to Yarn Fabric 1.19.2
 * (Gradle 8.10.2, Fabric Loom 1.8.13, Java 17), preserving sourceSets,
 * publishing, excludes, LICENSE packaging, and optional integrations.
 * All Gradle DSL parsing and span-safe text rewriting delegates to shared [GradleDslParser].
 */
internal class Fabric1182GradleBuildPass(
    private val sdk: Fabric1182SdkContext,
    edits: Fabric1182Edits? = null,
) : Fabric1182PlannedPass(edits) {
    override val name = "Fabric 1.18.2 -> 1.19.2 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.1182.gradle-wrapper",
        "fabric.1182.loom-plugin",
        "fabric.1182.java-release",
        "fabric.1182.gradle-properties",
        "fabric.1182.dependency-coord",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"
        const val TARGET_JAVA = 17

        private val OLD_JAVA_VERSIONS = setOf(
            "JavaVersion.VERSION_8",
            "JavaVersion.VERSION_1_8",
            "JavaVersion.VERSION_11",
            "JavaVersion.VERSION_16",
        )
        private val OLD_RELEASE_NUMBERS = setOf("8", "11", "16")
        private val HARDCODED_YARN_COORD = Regex("""^net\.fabricmc:yarn:1\.18\.2\+build\.\d+(:v2)?$""")

        /** Maps Gradle property keys used by Fabric projects to fabric.mod.json mod IDs. */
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

        /** Maps Maven group:artifact prefixes to (fabric.mod.json id, target group:artifact). */
        private val DEP_MOD_BY_COORD = listOf(
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "mezz.jei:jei-1.18.2-fabric:" to ("jei" to "mezz.jei:jei-1.19.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1182ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.18.2" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    private fun lineOfOffset(source: String, offset: Int): Int {
        val clamped = offset.coerceIn(0, source.length)
        var line = 1
        for (i in 0 until clamped) {
            if (source[i] == '\n') line++
        }
        return line
    }

    private fun statementDeletionSpan(source: String, startOffset: Int, endOffset: Int): Pair<Int, Int> {
        var lineStart = startOffset
        while (lineStart > 0 && (source[lineStart - 1] == ' ' || source[lineStart - 1] == '\t')) {
            lineStart--
        }
        val atLineStart = lineStart == 0 || source[lineStart - 1] == '\n' || source[lineStart - 1] == '\r'
        var lineEnd = endOffset
        while (lineEnd < source.length && (source[lineEnd] == ' ' || source[lineEnd] == '\t')) {
            lineEnd++
        }
        val endsLine = lineEnd == source.length || source[lineEnd] == '\n' || source[lineEnd] == '\r'
        if (atLineStart && endsLine) {
            if (lineEnd < source.length && source[lineEnd] == '\r') lineEnd++
            if (lineEnd < source.length && source[lineEnd] == '\n') lineEnd++
            return lineStart to lineEnd
        }
        return startOffset to endOffset
    }

    override fun plan(projectDir: Path, edits: Fabric1182Edits): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1182ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode == Fabric1182ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric.1182.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[AMBIGUOUS_TARGET] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1182ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric.1182.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[UNSUPPORTED_LOADER_API] This Yarn Fabric backend does not accept official Mojang-mapped Fabric 1.18.2 projects."
                )
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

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
                        "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION with pinned SHA-256",
                        "gradle-wrapper.properties (1.18.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "fabric.1182.gradle-wrapper",
                    )
                )
                accepted.add("fabric.1182.gradle-wrapper")
                edits.replace(wrapperProps, updated)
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
                    "minecraft_version", "mc_version" -> "1.19.2"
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
                                                "fabric.1182.gradle-properties",
                                                propsFile,
                                                i + 1,
                                                "[MISSING_TARGET_SDK] Missing target SDK JAR for property '$key' (mod id '$modId')."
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
                            "Update gradle.properties '$key' from target SDK lock",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            "fabric.1182.gradle-properties",
                        )
                    )
                    accepted.add("fabric.1182.gradle-properties")
                    changed = true
                }
            }
            if (changed) {
                edits.replace(propsFile, updatedLines.joinToString(nl))
            }
        }

        // 3. build.gradle / build.gradle.kts via shared GradleDslParser
        val buildFile = root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle")
        if (buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val dialect = GradleDslDialect.fromFileName(buildFile.fileName.toString())
            val doc = GradleDslParser.parse(orig, dialect)
            if (!doc.isBalanced) {
                val diag = doc.diagnostics.first()
                refusals.add(
                    RuleRefusal(
                        "fabric.1182.loom-plugin",
                        buildFile,
                        lineOfOffset(orig, diag.offset),
                        "[INVALID_BUILD_DSL] Malformed Gradle build script (${diag.kind}): ${diag.message}"
                    )
                )
                return PassResult(
                    passName = name,
                    changes = changes,
                    notes = notes,
                    refusals = refusals,
                    acceptedMatches = accepted,
                    registeredRuleIds = registeredRuleIds,
                )
            }

            val dslEdits = mutableListOf<GradleDslTextEdit>()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"

            // 3a. plugins { ... }: pin fabric-loom, remove legacy loom-quiltflower
            for (stmt in doc.statementsIn("plugins")) {
                val pluginId = Fabric1182ProjectLayout.extractPluginId(stmt, dialect) ?: continue
                when (pluginId) {
                    TARGET_LOOM_PLUGIN -> {
                        val verSpan = stmt.clauseValueSpan("version") ?: continue
                        val verTok = stmt.tokens.firstOrNull {
                            it.kind == GradleDslTokenKind.STRING &&
                                it.startOffset == verSpan.startOffset &&
                                it.endOffset == verSpan.endOffset
                        } ?: continue
                        val currentVer = verTok.unquotedLiteralOrNull(dialect) ?: continue
                        if (currentVer != TARGET_LOOM_VERSION) {
                            val q = if (info.isKotlinDsl || verTok.quoteStyle == GradleStringQuoteStyle.DOUBLE) "\"" else "'"
                            val rep = "$q$TARGET_LOOM_VERSION$q"
                            dslEdits.add(GradleDslTextEdit(verTok.startOffset, verTok.endOffset, rep))
                            changes.add(
                                Change(
                                    buildFile,
                                    lineOfOffset(orig, verTok.startOffset),
                                    "Pin Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                                    stmt.rawText,
                                    stmt.rawText.replaceRange(
                                        verTok.startOffset - stmt.startOffset,
                                        verTok.endOffset - stmt.startOffset,
                                        rep,
                                    ),
                                    Confidence.HIGH,
                                    "fabric.1182.loom-plugin",
                                )
                            )
                            accepted.add("fabric.1182.loom-plugin")
                        }
                    }
                    "io.github.juuxel.loom-quiltflower" -> {
                        val (delStart, delEnd) = statementDeletionSpan(orig, stmt.startOffset, stmt.endOffset)
                        dslEdits.add(GradleDslTextEdit(delStart, delEnd, ""))
                        changes.add(
                            Change(
                                buildFile,
                                lineOfOffset(orig, stmt.startOffset),
                                "Remove obsolete dev-only io.github.juuxel.loom-quiltflower plugin incompatible with Loom $TARGET_LOOM_VERSION",
                                stmt.rawText.trim(),
                                "(removed)",
                                Confidence.HIGH,
                                "fabric.1182.loom-plugin",
                            )
                        )
                        accepted.add("fabric.1182.loom-plugin")
                    }
                }
            }

            // 3b. Loom 0.11/0.12 implicitly applied Gradle's 'idea' plugin; Loom 1.8.13 does not.
            // If build.gradle configures a top-level `idea { ... }` block without applying 'idea', add it.
            val hasIdeaBlock = doc.blocks("idea").isNotEmpty()
            val hasIdeaPlugin = doc.statementsIn("plugins").any { stmt ->
                Fabric1182ProjectLayout.extractPluginId(stmt, dialect) == "idea" ||
                    (stmt.tokens.size == 1 && stmt.tokens[0].kind == GradleDslTokenKind.IDENTIFIER && stmt.tokens[0].text == "idea")
            } || doc.calls(ownerChain = emptyList(), target = "apply").any { stmt ->
                stmt.mapEntries.any { it.key == "plugin" && it.valueLiteralOrNull == "idea" }
            }
            if (hasIdeaBlock && !hasIdeaPlugin) {
                val pluginsBlock = doc.blocks("plugins").firstOrNull()
                if (pluginsBlock != null) {
                    var pos = pluginsBlock.bodyStartOffset
                    while (pos < pluginsBlock.bodyEndOffset && (orig[pos] == ' ' || orig[pos] == '\t')) pos++
                    val insertion = if (pos < pluginsBlock.bodyEndOffset && (orig[pos] == '\r' || orig[pos] == '\n')) {
                        if (orig[pos] == '\r' && pos + 1 < pluginsBlock.bodyEndOffset && orig[pos + 1] == '\n') pos += 2
                        else pos++
                        if (info.isKotlinDsl) "    idea$nl" else "    id 'idea'$nl"
                    } else {
                        if (info.isKotlinDsl) "${nl}    idea$nl" else "${nl}    id 'idea'$nl"
                    }
                    dslEdits.add(GradleDslTextEdit(pos, pos, insertion))
                    changes.add(
                        Change(
                            buildFile,
                            lineOfOffset(orig, pos),
                            "Apply Gradle 'idea' plugin explicitly (no longer auto-applied by Loom $TARGET_LOOM_VERSION)",
                            "idea { ... } (without idea plugin)",
                            insertion.trim(),
                            Confidence.HIGH,
                            "fabric.1182.loom-plugin",
                        )
                    )
                    accepted.add("fabric.1182.loom-plugin")
                } else if (!info.isKotlinDsl) {
                    val insertion = "apply plugin: 'idea'$nl"
                    dslEdits.add(GradleDslTextEdit(0, 0, insertion))
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Apply Gradle 'idea' plugin explicitly (no longer auto-applied by Loom $TARGET_LOOM_VERSION)",
                            "idea { ... } (without idea plugin)",
                            insertion.trim(),
                            Confidence.HIGH,
                            "fabric.1182.loom-plugin",
                        )
                    )
                    accepted.add("fabric.1182.loom-plugin")
                }
            }

            // 3c. Ensure Java 17 target if older source/target compatibility or release is present
            for (qname in doc.allQualifiedNames) {
                if (qname.name in OLD_JAVA_VERSIONS) {
                    val rep = "JavaVersion.VERSION_$TARGET_JAVA"
                    dslEdits.add(GradleDslTextEdit(qname.startOffset, qname.endOffset, rep))
                    changes.add(
                        Change(
                            buildFile,
                            lineOfOffset(orig, qname.startOffset),
                            "Upgrade Java release to $TARGET_JAVA for Fabric 1.19.2",
                            qname.name,
                            rep,
                            Confidence.HIGH,
                            "fabric.1182.java-release",
                        )
                    )
                    accepted.add("fabric.1182.java-release")
                }
            }
            for (stmt in doc.assignments()) {
                val target = stmt.assignmentTarget ?: continue
                if (target == "options.release" || target.endsWith(".options.release")) {
                    val valSpan = stmt.assignmentValueSpan ?: continue
                    val oldNum = valSpan.slice(orig).trim()
                    if (oldNum in OLD_RELEASE_NUMBERS) {
                        val rep = TARGET_JAVA.toString()
                        dslEdits.add(GradleDslTextEdit(valSpan.startOffset, valSpan.endOffset, rep))
                        changes.add(
                            Change(
                                buildFile,
                                lineOfOffset(orig, stmt.startOffset),
                                "Upgrade Java release to $TARGET_JAVA for Fabric 1.19.2",
                                "$target = $oldNum",
                                "$target = $rep",
                                Confidence.HIGH,
                                "fabric.1182.java-release",
                            )
                        )
                        accepted.add("fabric.1182.java-release")
                    }
                }
            }
            for (stmt in doc.calls()) {
                val target = stmt.callTarget ?: continue
                if (target == "options.release.set" || target.endsWith(".options.release.set")) {
                    val argSpan = stmt.callArgumentsSpan ?: continue
                    val oldNum = argSpan.slice(orig).trim()
                    if (oldNum in OLD_RELEASE_NUMBERS) {
                        val rep = TARGET_JAVA.toString()
                        dslEdits.add(GradleDslTextEdit(argSpan.startOffset, argSpan.endOffset, rep))
                        changes.add(
                            Change(
                                buildFile,
                                lineOfOffset(orig, stmt.startOffset),
                                "Upgrade Java release to $TARGET_JAVA for Fabric 1.19.2",
                                "$target($oldNum)",
                                "$target($rep)",
                                Confidence.HIGH,
                                "fabric.1182.java-release",
                            )
                        )
                        accepted.add("fabric.1182.java-release")
                    }
                }
            }

            // 3d. Hardcoded dependency coordinates strictly inside dependencies { ... } blocks
            val yarnVer = sdk.targetYarnVersion
            for (stmt in doc.allStatements) {
                if (stmt.ownerChain.lastOrNull() != "dependencies") continue
                for (tok in stmt.tokens) {
                    if (tok.kind != GradleDslTokenKind.STRING) continue
                    val delim = Fabric1182ProjectLayout.stringDelimiter(tok) ?: continue
                    val inner = Fabric1182ProjectLayout.rawStringInnerOrNull(tok) ?: continue

                    var matchedCoord = false
                    for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                        if (!inner.startsWith(oldPrefix)) continue
                        matchedCoord = true
                        val (modId, newGroupArt) = modPair
                        val oldVer = inner.removePrefix(oldPrefix)
                        if (tok.hasInterpolation || oldVer.startsWith("\${") || oldVer.startsWith("$")) {
                            if (newGroupArt != oldPrefix.removeSuffix(":")) {
                                val replacement = "$delim$newGroupArt:$oldVer$delim"
                                dslEdits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, replacement))
                                changes.add(
                                    Change(
                                        buildFile,
                                        lineOfOffset(orig, tok.startOffset),
                                        "Retarget Maven artifact coordinate for $modId to 1.19.2",
                                        tok.text,
                                        replacement,
                                        Confidence.HIGH,
                                        "fabric.1182.dependency-coord",
                                    )
                                )
                                accepted.add("fabric.1182.dependency-coord")
                            }
                            break
                        }
                        val targetMod = sdk.targetModsById[modId]
                        if (targetMod == null) {
                            if (sdk.sdkPair != null) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.1182.dependency-coord",
                                        buildFile,
                                        lineOfOffset(orig, tok.startOffset),
                                        "[MISSING_TARGET_SDK] Missing target SDK JAR for dependency '$oldPrefix' (mod id '$modId')."
                                    )
                                )
                            }
                            break
                        }
                        val replacement = "$delim$newGroupArt:${targetMod.version}$delim"
                        if (replacement != tok.text) {
                            dslEdits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, replacement))
                            changes.add(
                                Change(
                                    buildFile,
                                    lineOfOffset(orig, tok.startOffset),
                                    "Update hardcoded dependency coordinate for $modId from target SDK lock",
                                    tok.text,
                                    replacement,
                                    Confidence.HIGH,
                                    "fabric.1182.dependency-coord",
                                )
                            )
                            accepted.add("fabric.1182.dependency-coord")
                        }
                        break
                    }
                    if (matchedCoord) continue

                    if (!tok.hasInterpolation && inner == "com.mojang:minecraft:1.18.2") {
                        val rep = "${delim}com.mojang:minecraft:1.19.2$delim"
                        dslEdits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                        changes.add(
                            Change(
                                buildFile,
                                lineOfOffset(orig, tok.startOffset),
                                "Update hardcoded Minecraft dependency to 1.19.2",
                                tok.text,
                                rep,
                                Confidence.HIGH,
                                "fabric.1182.dependency-coord",
                            )
                        )
                        accepted.add("fabric.1182.dependency-coord")
                        continue
                    }

                    if (yarnVer != null && !tok.hasInterpolation) {
                        val ym = HARDCODED_YARN_COORD.matchEntire(inner)
                        if (ym != null) {
                            val suffix = ym.groupValues[1]
                            val rep = "${delim}net.fabricmc:yarn:$yarnVer$suffix$delim"
                            dslEdits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                            changes.add(
                                Change(
                                    buildFile,
                                    lineOfOffset(orig, tok.startOffset),
                                    "Update hardcoded Yarn dependency to $yarnVer",
                                    tok.text,
                                    rep,
                                    Confidence.HIGH,
                                    "fabric.1182.dependency-coord",
                                )
                            )
                            accepted.add("fabric.1182.dependency-coord")
                        }
                    }
                }
            }

            if (dslEdits.isNotEmpty()) {
                val updated = GradleDslParser.applyEdits(orig, dslEdits)
                if (updated != orig) {
                    notes.add(ReportNote("Build", "Preserved sourceSets, publishing, LICENSE, excludes, and optional integrations."))
                    edits.replace(buildFile, updated)
                }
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
}

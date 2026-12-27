package com.modporter.rules.fabric1201to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Migrates a Yarn Fabric 1.20.1 Gradle build (Loom 1.8.x, Gradle 8.x, Java 17)
 * to Yarn Fabric 1.21.1 (Loom 1.14.4 remap plugin, Gradle 9.2.1, Java 21),
 * strictly preserving project layout, sourceSets, publishing, nested includes,
 * excludes, LICENSE packaging, and optional compileOnly integrations.
 */
internal class Fabric1201GradleBuildPass(
    sdk: Fabric1201SdkContext,
) : Fabric1201ProjectPass(sdk, startsRun = true) {
    override val name = "Fabric 1.20.1 -> 1.21.1 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.h1.gradle-wrapper",
        "fabric.h1.loom-plugin",
        "fabric.h1.java-release",
        "fabric.h1.archives-base-name",
        "fabric.h1.mixin-legacy-ap",
        "fabric.h1.gradle-properties",
        "fabric.h1.dependency-coord",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "9.7.0"
        const val TARGET_GRADLE_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom-remap"
        const val TARGET_LOOM_VERSION = "1.18.2"
        const val TARGET_JAVA = 21

        /** Maps Gradle property keys used by Fabric projects to fabric.mod.json mod IDs (never project names). */
        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "fapi_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "mod_menu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "clothconfig_version" to "cloth-config",
            "architectury_version" to "architectury",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        /** Maps Maven group:artifact prefixes to fabric.mod.json mod IDs for target version lookup. */
        private val DEP_MOD_BY_COORD = listOf(
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "me.shedaniel:RoughlyEnoughItems-api-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-api-fabric"),
            "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric"),
            "dev.architectury:architectury-fabric:" to ("architectury" to "dev.architectury:architectury-fabric"),
            "mezz.jei:jei-1.20.1-fabric:" to ("jei" to "mezz.jei:jei-1.21.1-fabric"),
            "mezz.jei:jei-1.20.1-fabric-api:" to ("jei" to "mezz.jei:jei-1.21.1-fabric-api"),
            "mezz.jei:jei-1.20.1-common-api:" to ("jei" to "mezz.jei:jei-1.21.1-common-api"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201ProjectLayout.inspect(root)
        val staging = sdk.staging(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode == Fabric1201ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric.h1.loom-plugin",
                    root.resolve("build.gradle"),
                    1,
                    "Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1201ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric.h1.loom-plugin",
                    root.resolve("build.gradle"),
                    1,
                    "This Yarn H1 backend does not accept official Mojang-mapped Fabric 1.20.1 projects."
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
                        "gradle-wrapper.properties (1.20.1)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "fabric.h1.gradle-wrapper",
                    )
                )
                accepted.add("fabric.h1.gradle-wrapper")
                if (write) staging.stageWrite(wrapperProps, updated)
            }
        }

        // 2. gradle.properties
        // Discover ${prop} placeholders referenced by fabric.mod.json depends.{minecraft,java}
        val fmjMcRangeProps = linkedSetOf<String>()
        val fmjJavaRangeProps = linkedSetOf<String>()
        val placeholderRx = Regex("""^\$\{([A-Za-z0-9_.-]+)\}$""")
        for (resRoot in info.resourceRoots) {
            val fmj = resRoot.resolve("fabric.mod.json")
            if (!fmj.isRegularFile()) continue
            val obj = runCatching { Json.parseToJsonElement(fmj.readText().removePrefix("\uFEFF")).jsonObject }.getOrNull() ?: continue
            val deps = obj["depends"] as? JsonObject ?: continue
            fun collectPlaceholders(key: String, dest: MutableSet<String>) {
                when (val el = deps[key]) {
                    is JsonPrimitive -> if (el.isString) placeholderRx.matchEntire(el.content.trim())?.let { dest.add(it.groupValues[1]) }
                    is JsonArray -> for (item in el) {
                        if (item is JsonPrimitive && item.isString) {
                            placeholderRx.matchEntire(item.content.trim())?.let { dest.add(it.groupValues[1]) }
                        }
                    }
                    else -> Unit
                }
            }
            collectPlaceholders("minecraft", fmjMcRangeProps)
            collectPlaceholders("java", fmjJavaRangeProps)
        }
        fun isBelowJava21Range(raw: String): Boolean {
            val m = Regex("""^(?:>=|=)?(\d+)$""").matchEntire(raw.trim()) ?: return false
            return (m.groupValues[1].toIntOrNull() ?: return false) in 8..20
        }

        val propsFile = root.resolve("gradle.properties")
        val rootBuildTextForProps = root.resolve("build.gradle").takeIf { it.isRegularFile() }?.readText().orEmpty()
        val yarnUsesBuildNumberOnly = Regex("""\+build\.\$\{(?:project\.)?yarn_mappings\}""").containsMatchIn(rootBuildTextForProps)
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

                val newVal: String? = when {
                    key == "minecraft_version" -> "1.21.1"
                    key == "yarn_mappings" -> sdk.targetYarnVersion?.let { ty ->
                        if (yarnUsesBuildNumberOnly && Regex("""^\d+$""").matches(oldVal.trim())) {
                            val build = Regex("""^1\.21\.1\+build\.(\d+)$""").matchEntire(ty)?.groupValues?.get(1)
                            if (build == null) {
                                refusals.add(RuleRefusal("fabric.h1.gradle-properties", propsFile, i + 1,
                                    "Cannot prove the numeric Yarn build from target mapping '$ty'."))
                            }
                            build
                        } else {
                            ty
                        }
                    }
                    key in fmjMcRangeProps && Fabric1201ProjectLayout.is120LockedMinecraftRange(oldVal) -> "~1.21.1"
                    key in fmjJavaRangeProps && isBelowJava21Range(oldVal) -> ">=$TARGET_JAVA"
                    else -> {
                        val modId = DEP_MOD_BY_PROP[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version
                                ?: run {
                                    // Preserve original if target SDK does not supply an override? No, fail loudly if required mod is missing!
                                    if (sdk.sdkPair != null) {
                                        refusals.add(
                                            RuleRefusal(
                                                "fabric.h1.gradle-properties",
                                                propsFile,
                                                i + 1,
                                                "Missing target SDK JAR for property '$key' (mod id '$modId')."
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
                            "fabric.h1.gradle-properties",
                        )
                    )
                    accepted.add("fabric.h1.gradle-properties")
                    changed = true
                }
            }
            if (changed && write) {
                staging.stageWrite(propsFile, updatedLines.joinToString(nl))
            }
        }

        // 3. build.gradle
        val buildFile = root.resolve("build.gradle")
        if (buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            var updated = orig

            // Loom plugin (plugins {} block and allprojects/subprojects apply plugin)
            val loomRegex = Regex("""id\s+(['"])fabric-loom\1\s+version\s+(['"])[^'"]+\2""")
            if (loomRegex.containsMatchIn(updated)) {
                val replaced = loomRegex.replace(updated, "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'")
                if (replaced != updated) {
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Switch Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                            loomRegex.find(updated)!!.value,
                            "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'",
                            Confidence.HIGH,
                            "fabric.h1.loom-plugin",
                        )
                    )
                    accepted.add("fabric.h1.loom-plugin")
                    updated = replaced
                }
            }
            val applyLoomRx = Regex("""apply\s+plugin\s*:\s*(['"])fabric-loom\1""")
            if (applyLoomRx.containsMatchIn(updated)) {
                val before = applyLoomRx.find(updated)!!.value
                updated = applyLoomRx.replace(updated, "apply plugin: '$TARGET_LOOM_PLUGIN'")
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Switch applied Fabric Loom plugin to $TARGET_LOOM_PLUGIN for Loom 1.18 remap builds",
                        before,
                        "apply plugin: '$TARGET_LOOM_PLUGIN'",
                        Confidence.HIGH,
                        "fabric.h1.loom-plugin",
                    )
                )
                accepted.add("fabric.h1.loom-plugin")
            }
            // Loom 1.18 subproject Jar-in-Jar: split `implementation include(project(path: ':sub', configuration: 'namedElements'))`
            // so compile uses namedElements while JiJ bundles the Intermediary-remapped subproject JAR.
            val subJijRx = Regex(
                """(?m)^([ \t]*)(implementation|api|modImplementation)\s+include\s*\(\s*project\s*\(\s*path\s*:\s*(['"])([^'"]+)\3\s*,\s*configuration\s*:\s*(['"])namedElements\5\s*\)\s*\)\s*$"""
            )
            if (subJijRx.containsMatchIn(updated)) {
                val before = subJijRx.find(updated)!!.value.trim()
                updated = subJijRx.replace(updated) { m ->
                    val ind = m.groupValues[1]
                    val cfg = m.groupValues[2]
                    val subPath = m.groupValues[4]
                    "${ind}${cfg} project(path: \"$subPath\", configuration: \"namedElements\")${nl}${ind}include project(\"$subPath\")"
                }
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Split subproject namedElements include so Loom 1.18 bundles remapped Intermediary JAR",
                        before,
                        "implementation project(path: ..., configuration: \"namedElements\") + include project(...)",
                        Confidence.HIGH,
                        "fabric.h1.loom-plugin",
                    )
                )
                accepted.add("fabric.h1.loom-plugin")
            }

            // Java 17 -> 21: scope-aware rewrite for Gradle 9
            // - Top-level: `java.sourceCompatibility = JavaVersion.VERSION_21`
            // - Inside `java { ... }`: keep `sourceCompatibility = JavaVersion.VERSION_21`
            // - Inside other blocks (e.g., legacy `jar { sourceCompatibility = ... }`): `project.java.sourceCompatibility = JavaVersion.VERSION_21`
            run {
                val lines = updated.split(Regex("""\r?\n""")).toMutableList()
                var braceDepth = 0
                var javaBlockDepth: Int? = null
                val chainedCompatRx = Regex("""^([ \t]*)(?:project\.)?(?:java\.)?(sourceCompatibility|targetCompatibility)\s*=\s*(?:project\.)?(?:java\.)?(sourceCompatibility|targetCompatibility)\s*=\s*(?:JavaVersion\.VERSION_(?:1_8|11|17|21)|'(?:1\.8|8|11|17|21)'|"(?:1\.8|8|11|17|21)"|1\.8|8|11|17|21)([ \t]*;?[ \t]*(?://.*)?)$""")
                val compatRx = Regex("""^([ \t]*)(?:project\.)?(?:java\.)?(sourceCompatibility|targetCompatibility)\s*=\s*(?:JavaVersion\.VERSION_(?:1_8|11|17|21)|'(?:1\.8|8|11|17|21)'|"(?:1\.8|8|11|17|21)"|1\.8|8|11|17|21)([ \t]*;?[ \t]*(?://.*)?)$""")
                var compatChanged = false
                for (i in lines.indices) {
                    val line = lines[i]
                    val trimmed = line.trim()
                    if (javaBlockDepth == null && Regex("""^java\s*\{""").containsMatchIn(trimmed)) {
                        javaBlockDepth = braceDepth + 1
                    }
                    val cm = chainedCompatRx.matchEntire(line)
                    val m = if (cm == null) compatRx.matchEntire(line) else null
                    if (cm != null) {
                        val indent = cm.groupValues[1]
                        val prop1 = cm.groupValues[2]
                        val prop2 = cm.groupValues[3]
                        val tail = cm.groupValues[4]
                        val replacement = when {
                            javaBlockDepth != null && braceDepth >= javaBlockDepth ->
                                "$indent$prop1 = JavaVersion.VERSION_$TARGET_JAVA; $prop2 = JavaVersion.VERSION_$TARGET_JAVA$tail"
                            braceDepth == 0 ->
                                "${indent}java.$prop1 = JavaVersion.VERSION_$TARGET_JAVA; java.$prop2 = JavaVersion.VERSION_$TARGET_JAVA$tail"
                            else ->
                                "${indent}project.java.$prop1 = JavaVersion.VERSION_$TARGET_JAVA; project.java.$prop2 = JavaVersion.VERSION_$TARGET_JAVA$tail"
                        }
                        if (replacement != line) {
                            lines[i] = replacement
                            compatChanged = true
                            changes.add(
                                Change(
                                    buildFile,
                                    i + 1,
                                    "Upgrade chained Java $prop1/$prop2 to $TARGET_JAVA for Fabric 1.21.1 (Gradle 9 scope-safe)",
                                    line.trim(),
                                    replacement.trim(),
                                    Confidence.HIGH,
                                    "fabric.h1.java-release",
                                )
                            )
                            accepted.add("fabric.h1.java-release")
                        }
                    } else if (m != null) {
                        val indent = m.groupValues[1]
                        val prop = m.groupValues[2]
                        val tail = m.groupValues[3]
                        val replacement = when {
                            javaBlockDepth != null && braceDepth >= javaBlockDepth -> "$indent$prop = JavaVersion.VERSION_$TARGET_JAVA$tail"
                            braceDepth == 0 -> "${indent}java.$prop = JavaVersion.VERSION_$TARGET_JAVA$tail"
                            else -> "${indent}project.java.$prop = JavaVersion.VERSION_$TARGET_JAVA$tail"
                        }
                        if (replacement != line) {
                            lines[i] = replacement
                            compatChanged = true
                            changes.add(
                                Change(
                                    buildFile,
                                    i + 1,
                                    "Upgrade Java $prop to $TARGET_JAVA for Fabric 1.21.1 (Gradle 9 scope-safe)",
                                    line.trim(),
                                    replacement.trim(),
                                    Confidence.HIGH,
                                    "fabric.h1.java-release",
                                )
                            )
                            accepted.add("fabric.h1.java-release")
                        }
                    }
                    val stripped = line.replace(Regex("""//.*$"""), "")
                    for (ch in stripped) {
                        when (ch) {
                            '{' -> braceDepth++
                            '}' -> {
                                braceDepth = (braceDepth - 1).coerceAtLeast(0)
                                if (javaBlockDepth != null && braceDepth < javaBlockDepth) {
                                    javaBlockDepth = null
                                }
                            }
                        }
                    }
                }
                if (compatChanged) {
                    updated = lines.joinToString(nl)
                }
            }
            // Fabric's Groovy template shares one local between JavaCompile and the
            // toolchain. Do not change a shared binding with another consumer.
            val targetLines = updated.lines()
            val targetVariable = Regex("""\btargetJavaVersion\b""")
            val uses = targetLines.withIndex().filter { targetVariable.containsMatchIn(it.value) }
            val release = Regex("""(?:it\.)?options\.release(?:\s*=\s*targetJavaVersion|\.set\(targetJavaVersion\))""")
            val declaration = Regex("""def\s+targetJavaVersion\s*=\s*17""")
            fun code(line: String) = line.substringBefore("//").trim().removeSuffix(";").trimEnd()
            if (uses.any { release.matches(code(it.value)) } && uses.any { declaration.matches(code(it.value)) }) {
                val binding = uses.singleOrNull { declaration.matches(code(it.value)) }
                val guard = "if (targetJavaVersion >= 10 || JavaVersion.current().isJava10Compatible()) {"
                val alias = "def javaVersion = JavaVersion.toVersion(targetJavaVersion)"
                val toolchain = "toolchain.languageVersion = JavaLanguageVersion.of(targetJavaVersion)"
                val guardedToolchain = listOf("java {", alias, "if (JavaVersion.current() < javaVersion) {", toolchain, "}", "}")
                val compileBlock = Regex("""tasks\.withType\(JavaCompile\)(?:\.configureEach)?\s*\{""")
                val encoding = Regex("""(?:it\.)?options\.encoding\s*=\s*(['"])UTF-8\1""")
                val releaseLine = uses.singleOrNull { release.matches(code(it.value)) }
                val safe = if (binding == null || releaseLine == null || binding.index >= releaseLine.index) false else {
                    val body = targetLines.subList(binding.index + 1, releaseLine.index)
                        .map(::code).filter(String::isNotEmpty)
                    // Match the complete closures, including their closing braces. A second use of
                    // the derived local (even via another alias or a GString) invalidates this proof.
                    val endCompile = if (body.lastOrNull() == guard) listOf("}", "}") else listOf("}")
                    val following = targetLines.drop(releaseLine.index + 1).map(::code).filter(String::isNotEmpty)
                    val consumers = following.drop(endCompile.size)
                    val remaining = uses.filter { it.index > releaseLine.index }.map { code(it.value) }
                    val provenToolchain = remaining.isEmpty() ||
                        remaining == listOf(alias, toolchain) && consumers.take(guardedToolchain.size) == guardedToolchain ||
                        remaining == listOf(toolchain) && consumers.take(3) == listOf("java {", toolchain, "}")
                    compileBlock.matches(body.firstOrNull().orEmpty()) &&
                        body.drop(1).dropLast(endCompile.size - 1).all { encoding.matches(it) } &&
                        following.take(endCompile.size) == endCompile && provenToolchain &&
                        uses.none { it.index < binding.index } &&
                        !updated.contains("/*") && !updated.contains("\"\"\"") && !updated.contains("'".repeat(3))
                }
                if (!safe) {
                    refusals.add(RuleRefusal("fabric.h1.java-release", buildFile, uses.first().index + 1,
                        "Cannot prove a unique Java 17 template binding and exclusive JavaCompile/toolchain uses of targetJavaVersion."))
                } else {
                    val line = requireNotNull(binding).index
                    val lines = targetLines.toMutableList()
                    val before = lines[line]
                    val after = before.replaceFirst("17", TARGET_JAVA.toString())
                    lines[line] = after
                    updated = lines.joinToString(nl)
                    changes.add(Change(buildFile, line + 1, "Upgrade shared JavaCompile release and toolchain",
                        before.trim(), after.trim(), Confidence.HIGH, "fabric.h1.java-release"))
                    accepted.add("fabric.h1.java-release")
                }
            }

            val javaUpdates = listOf(
                Regex("""options\.release\s*=\s*17\b""") to { _: MatchResult -> "options.release = $TARGET_JAVA" },
                Regex("""options\.release\.set\s*\(\s*17\s*\)""") to { _: MatchResult -> "options.release.set($TARGET_JAVA)" },
                Regex("""JavaLanguageVersion\.of\s*\(\s*17\s*\)""") to { _: MatchResult -> "JavaLanguageVersion.of($TARGET_JAVA)" },
                Regex("""\bjvmTarget\s*=\s*(['"]?)17\1(?![\w.'"])""") to { m: MatchResult -> "jvmTarget = ${m.groupValues[1]}$TARGET_JAVA${m.groupValues[1]}" },
                Regex("""jvmToolchain\s*\(\s*17\s*\)""") to { _: MatchResult -> "jvmToolchain($TARGET_JAVA)" },
                Regex("""JvmTarget\.JVM_17\b""") to { _: MatchResult -> "JvmTarget.JVM_$TARGET_JAVA" },
            )
            for ((rx, repFn) in javaUpdates) {
                if (rx.containsMatchIn(updated)) {
                    val firstMatch = rx.find(updated)!!
                    val before = firstMatch.value
                    val after = repFn(firstMatch)
                    updated = rx.replace(updated, repFn)
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Upgrade Java release to $TARGET_JAVA for Fabric 1.21.1",
                            before.trim(),
                            after.trim(),
                            Confidence.HIGH,
                            "fabric.h1.java-release",
                        )
                    )
                    accepted.add("fabric.h1.java-release")
                }
            }

            // Gradle 9 compatibility: archivesBaseName -> base.archivesName
            val abnAssign = Regex("""(?m)^(\s*)archivesBaseName\s*=\s*(.+?)\s*$""")
            if (abnAssign.containsMatchIn(updated)) {
                val before = abnAssign.find(updated)!!.value
                updated = abnAssign.replace(updated) { m ->
                    "${m.groupValues[1]}base { archivesName = ${m.groupValues[2]} }"
                }
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Replace deprecated archivesBaseName assignment with base.archivesName (Gradle 9)",
                        before.trim(),
                        "base { archivesName = ... }",
                        Confidence.HIGH,
                        "fabric.h1.archives-base-name",
                    )
                )
                accepted.add("fabric.h1.archives-base-name")
            }
            if (updated.contains("project.archivesBaseName")) {
                updated = updated.replace("project.archivesBaseName", "project.base.archivesName.get()")
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Replace deprecated project.archivesBaseName read with project.base.archivesName.get() (Gradle 9)",
                        "project.archivesBaseName",
                        "project.base.archivesName.get()",
                        Confidence.HIGH,
                        "fabric.h1.archives-base-name",
                    )
                )
                accepted.add("fabric.h1.archives-base-name")
            }
            val abnValueRef = Regex("""([:=]\s*)archivesBaseName\b""")
            if (abnValueRef.containsMatchIn(updated)) {
                val before = abnValueRef.find(updated)!!.value
                updated = abnValueRef.replace(updated) { m -> "${m.groupValues[1]}project.base.archivesName.get()" }
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Replace deprecated archivesBaseName property reference with project.base.archivesName.get() (Gradle 9)",
                        before.trim(),
                        "project.base.archivesName.get()",
                        Confidence.HIGH,
                        "fabric.h1.archives-base-name",
                    )
                )
                accepted.add("fabric.h1.archives-base-name")
            }

            // Hardcoded Maven dependency coordinates (e.g., modCompileOnly "me.shedaniel:RoughlyEnoughItems-fabric:12.0.613")
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRegex = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                val matches = coordRegex.findAll(updated).toList()
                for (m in matches) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("$")) {
                        // Coordinate prefix itself changed (e.g., jei-1.20.1-fabric -> jei-1.21.1-fabric)
                        if (!newGroupArt.equals(oldPrefix.removeSuffix(":"))) {
                            val replacement = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, replacement)
                            changes.add(
                                Change(
                                    buildFile,
                                    1,
                                    "Retarget Maven artifact coordinate for $modId to 1.21.1",
                                    m.value,
                                    replacement,
                                    Confidence.HIGH,
                                    "fabric.h1.dependency-coord",
                                )
                            )
                            accepted.add("fabric.h1.dependency-coord")
                        }
                        continue
                    }
                    val targetMod = sdk.targetModsById[modId]
                    if (targetMod == null) {
                        if (sdk.sdkPair != null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.dependency-coord",
                                    buildFile,
                                    1,
                                    "Missing target SDK JAR for dependency coordinate '$oldPrefix$oldVer' (mod id '$modId')."
                                )
                            )
                        }
                        continue
                    }
                    val replacement = "${m.groupValues[1]}$newGroupArt:${targetMod.version}${m.groupValues[1]}"
                    if (replacement != m.value) {
                        updated = updated.replace(m.value, replacement)
                        changes.add(
                            Change(
                                buildFile,
                                1,
                                "Update hardcoded dependency coordinate for $modId from target SDK lock",
                                m.value,
                                replacement,
                                Confidence.HIGH,
                                "fabric.h1.dependency-coord",
                            )
                        )
                        accepted.add("fabric.h1.dependency-coord")
                    }
                }
            }

            // Ensure legacy Mixin AP when project ships mixins (required for refmap + custom InjectionPoint)
            if (info.mixinDeclarations.isNotEmpty() && !updated.contains("useLegacyMixinAp")) {
                val archiveBase = info.properties["archives_base_name"] ?: info.modId ?: "mod"
                val refmapBlock = "${nl}loom {${nl}\tmixin {${nl}\t\tuseLegacyMixinAp.set(true)${nl}\t\tdefaultRefmapName.set(\"$archiveBase-refmap.json\")${nl}\t}${nl}}${nl}"
                updated = updated.trimEnd() + nl + refmapBlock
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Enable Loom legacy Mixin AP and default refmap for Yarn 1.21.1 mixins",
                        "(no loom.mixin block)",
                        "loom { mixin { useLegacyMixinAp = true; defaultRefmapName = \"$archiveBase-refmap.json\" } }",
                        Confidence.HIGH,
                        "fabric.h1.mixin-legacy-ap",
                    )
                )
                accepted.add("fabric.h1.mixin-legacy-ap")
                notes.add(ReportNote("Build", "Preserved sourceSets, publishing, apiJar, LICENSE, excludes, and nested include declarations."))
            }

            // Gradle 9 removed jcenter() from RepositoryHandler
            val jcenterRx = Regex("""(?m)^([ \t]*)jcenter\s*\(\s*\)\s*$""")
            if (jcenterRx.containsMatchIn(updated)) {
                val hasMavenCentral = updated.contains("mavenCentral()")
                updated = jcenterRx.replace(updated) { m ->
                    if (hasMavenCentral) "${m.groupValues[1]}// removed deprecated jcenter() for Gradle 9" else "${m.groupValues[1]}mavenCentral()"
                }
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Remove/replace Gradle-9-removed jcenter() repository in build.gradle",
                        "jcenter()",
                        if (hasMavenCentral) "(removed; mavenCentral already present)" else "mavenCentral()",
                        Confidence.HIGH,
                        "fabric.h1.gradle-wrapper",
                    )
                )
                accepted.add("fabric.h1.gradle-wrapper")
            }

            if (updated != orig && write) {
                staging.stageWrite(buildFile, updated)
            }
        }

        // 4. Migrate settings.gradle (remove Gradle-9-removed jcenter()) and subproject build.gradle files
        val settingsFile = root.resolve("settings.gradle")
        if (settingsFile.isRegularFile()) {
            val settingsOrig = settingsFile.readText()
            val jcenterSettingsRx = Regex("""(?m)^([ \t]*)jcenter\s*\(\s*\)\s*$""")
            if (jcenterSettingsRx.containsMatchIn(settingsOrig)) {
                val hasMc = settingsOrig.contains("mavenCentral()")
                val settingsUpdated = jcenterSettingsRx.replace(settingsOrig) { m ->
                    if (hasMc) "${m.groupValues[1]}// removed deprecated jcenter() for Gradle 9" else "${m.groupValues[1]}mavenCentral()"
                }
                changes.add(
                    Change(
                        settingsFile,
                        1,
                        "Remove/replace Gradle-9-removed jcenter() repository in settings.gradle",
                        "jcenter()",
                        if (hasMc) "(removed; mavenCentral already present)" else "mavenCentral()",
                        Confidence.HIGH,
                        "fabric.h1.gradle-wrapper",
                    )
                )
                accepted.add("fabric.h1.gradle-wrapper")
                if (write) staging.stageWrite(settingsFile, settingsUpdated)
            }
            val settingsText = settingsOrig
            val includeRx = Regex("""(?m)^\s*include\s*\(?\s*([^\r\n)]+)""")
            val subNames = linkedSetOf<String>()
            for (m in includeRx.findAll(settingsText)) {
                for (q in Regex("""['"]([^'"]+)['"]""").findAll(m.groupValues[1])) {
                    val sub = q.groupValues[1].trim().removePrefix(":").replace(':', '/')
                    if (sub.isNotBlank() && ".." !in sub) subNames.add(sub)
                }
            }
            for (sub in subNames) {
                val subBuild = root.resolve(sub).resolve("build.gradle")
                if (!subBuild.isRegularFile()) continue
                val orig = subBuild.readText()
                var updated = orig
                val abnAssign = Regex("""(?m)^(\s*)archivesBaseName\s*=\s*(.+?)\s*$""")
                if (abnAssign.containsMatchIn(updated)) {
                    val before = abnAssign.find(updated)!!.value
                    updated = abnAssign.replace(updated) { m ->
                        "${m.groupValues[1]}base { archivesName = ${m.groupValues[2]} }"
                    }
                    changes.add(
                        Change(
                            subBuild,
                            1,
                            "Replace deprecated archivesBaseName assignment in subproject '$sub' with base.archivesName (Gradle 9)",
                            before.trim(),
                            "base { archivesName = ... }",
                            Confidence.HIGH,
                            "fabric.h1.archives-base-name",
                        )
                    )
                    accepted.add("fabric.h1.archives-base-name")
                }
                if (updated.contains("project.archivesBaseName")) {
                    updated = updated.replace("project.archivesBaseName", "project.base.archivesName.get()")
                    changes.add(
                        Change(
                            subBuild,
                            1,
                            "Replace deprecated project.archivesBaseName read in subproject '$sub'",
                            "project.archivesBaseName",
                            "project.base.archivesName.get()",
                            Confidence.HIGH,
                            "fabric.h1.archives-base-name",
                        )
                    )
                    accepted.add("fabric.h1.archives-base-name")
                }
                val subJavaRx = Regex("""options\.release\s*=\s*17\b""")
                if (subJavaRx.containsMatchIn(updated)) {
                    updated = subJavaRx.replace(updated, "options.release = $TARGET_JAVA")
                    changes.add(
                        Change(
                            subBuild,
                            1,
                            "Upgrade Java release to $TARGET_JAVA in subproject '$sub'",
                            "options.release = 17",
                            "options.release = $TARGET_JAVA",
                            Confidence.HIGH,
                            "fabric.h1.java-release",
                        )
                    )
                    accepted.add("fabric.h1.java-release")
                }
                val subFmj = root.resolve(sub).resolve("src/main/resources/fabric.mod.json")
                val subHasMixins = subFmj.isRegularFile() && runCatching {
                    val obj = Json.parseToJsonElement(subFmj.readText().removePrefix("\uFEFF")).jsonObject
                    (obj["mixins"] as? JsonArray)?.isNotEmpty() == true
                }.getOrDefault(false)
                if (subHasMixins && !updated.contains("useLegacyMixinAp")) {
                    val subNl = if (updated.contains("\r\n")) "\r\n" else "\n"
                    val subSlug = sub.replace('/', '-')
                    val subRefmapBlock = "${subNl}loom {${subNl}\tmixin {${subNl}\t\tuseLegacyMixinAp.set(true)${subNl}\t\tdefaultRefmapName.set(\"$subSlug-refmap.json\")${subNl}\t}${subNl}}${subNl}"
                    updated = updated.trimEnd() + subNl + subRefmapBlock
                    changes.add(
                        Change(
                            subBuild,
                            1,
                            "Enable Loom legacy Mixin AP in subproject '$sub' for Yarn 1.21.1 mixins",
                            "(no loom.mixin block)",
                            "loom { mixin { useLegacyMixinAp = true } }",
                            Confidence.HIGH,
                            "fabric.h1.mixin-legacy-ap",
                        )
                    )
                    accepted.add("fabric.h1.mixin-legacy-ap")
                }
                if (updated != orig && write) {
                    staging.stageWrite(subBuild, updated)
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

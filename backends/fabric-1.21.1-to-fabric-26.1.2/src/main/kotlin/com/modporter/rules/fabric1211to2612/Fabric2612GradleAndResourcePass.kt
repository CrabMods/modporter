package com.modporter.rules.fabric1211to2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates Fabric 1.21.1 Gradle/Loom/resources to unobfuscated Fabric 26.1.2
 * (Gradle 9.5.0, Loom 1.17.21, Java 25, Loader >=0.19.0 / 0.19.5).
 */
internal class Fabric2612GradleAndResourcePass(
    private val sdk: Fabric2612SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> 26.1.2 Gradle & Resources"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.h2.gradle-wrapper",
        "fabric.h2.loom-plugin",
        "fabric.h2.java-release",
        "fabric.h2.archives-base-name",
        "fabric.h2.unobf-configs",
        "fabric.h2.gradle-properties",
        "fabric.h2.dependency-coord",
        "fabric.h2.fabric-mod-json",
        "fabric.h2.mixin-compat-level",
        "fabric.h2.optional-mixin-guard",
        "fabric.h2.access-widener",
        "fabric.h2.pack-mcmeta",
        "fabric.h2.client-item-models",
        "fabric.h2.emit-generated-java",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        const val TARGET_GRADLE_VERSION = "9.5.0"
        const val TARGET_GRADLE_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom"
        const val TARGET_LOOM_VERSION = "1.17.21"
        const val TARGET_JAVA = 25

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "mezz.jei:jei-1.21.1-fabric:" to ("jei" to "mezz.jei:jei-26.1.2-fabric"),
            "mezz.jei:jei-1.21-fabric:" to ("jei" to "mezz.jei:jei-26.1.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric2612ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        // 1. Emit generated Java accessors (e.g., FoodData exhaustion accessor) without overwriting differing user files
        val generatedRelLower = linkedSetOf<String>()
        for (gen in sdk.generatedJava(root)) {
            val target = info.primaryJavaRoot.resolve(gen.relPath)
            val collides = Files.exists(target) && (!target.isRegularFile() || target.readText() != gen.source)
            if (collides) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.emit-generated-java",
                        target,
                        1,
                        "Generated file '${gen.relPath}' collides with existing user file; refusing to overwrite."
                    )
                )
                continue
            }
            generatedRelLower.add(gen.relPath.replace('\\', '/').lowercase())
            changes.add(Change(target, 1, gen.description, "(generated)", gen.relPath, Confidence.HIGH, "fabric.h2.emit-generated-java"))
            accepted.add(gen.ruleId)
            if (write) {
                Files.createDirectories(target.parent)
                target.writeText(gen.source)
            }
        }

        // 2. gradle-wrapper.properties -> Gradle 9.5.0 with pinned SHA-256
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
                changes.add(Change(wrapperProps, 1, "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for Loom $TARGET_LOOM_VERSION", "gradle-wrapper.properties (1.21.1)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "fabric.h2.gradle-wrapper"))
                accepted.add("fabric.h2.gradle-wrapper")
                if (write) wrapperProps.writeText(updated)
            }
        }

        // 3. gradle.properties (remove yarn_mappings, update versions from target SDK lock + dynamic build.gradle property map)
        val buildFile = root.resolve("build.gradle")
        val origBuildText = if (buildFile.isRegularFile()) buildFile.readText() else ""
        // Strip single-line // comments and block /* */ comments when checking whether a gradle.properties key is actually referenced
        val activeBuildText = origBuildText
            .replace(Regex("""/\*.*?\*/""", setOf(RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
        val dynamicDepModByProp = linkedMapOf<String, String>()
        dynamicDepModByProp.putAll(DEP_MOD_BY_PROP)
        if (activeBuildText.isNotEmpty()) {
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val modId = modPair.first
                val propRx = Regex("""['"]${Regex.escape(oldPrefix)}\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}['"]""")
                for (pm in propRx.findAll(activeBuildText)) {
                    dynamicDepModByProp.putIfAbsent(pm.groupValues[1], modId)
                }
            }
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
                if (key == "yarn_mappings") {
                    changes.add(Change(propsFile, idx + 1, "Remove obsolete yarn_mappings property for unobfuscated 26.1.2", line, "(removed)", Confidence.HIGH, "fabric.h2.gradle-properties"))
                    accepted.add("fabric.h2.gradle-properties")
                    changed = true
                    continue
                }
                val newVal: String? = when (key) {
                    "minecraft_version" -> "26.1.2"
                    else -> {
                        val modId = dynamicDepModByProp[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                val isReferenced = Regex("""\$\{(?:project\.)?${Regex.escape(key)}\}""").containsMatchIn(activeBuildText) ||
                                    Regex("""\bproject\.${Regex.escape(key)}\b""").containsMatchIn(activeBuildText)
                                if (sdk.sdkPair != null && isReferenced) {
                                    refusals.add(RuleRefusal("fabric.h2.gradle-properties", propsFile, idx + 1, "Missing target 26.1.2 SDK JAR for property '$key' (mod id '$modId')."))
                                }
                                null
                            }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(Change(propsFile, idx + 1, "Update gradle.properties '$key' from 26.1.2 SDK lock", "$key=$oldVal", "$key=$newVal", Confidence.HIGH, "fabric.h2.gradle-properties"))
                    accepted.add("fabric.h2.gradle-properties")
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (changed && write) propsFile.writeText(outLines.joinToString(nl))
        }

        // 4. build.gradle -> unobfuscated Loom 1.17.21, Java 25, standard configs, no mappings/legacy refmap
        if (buildFile.isRegularFile()) {
            val orig = origBuildText
            var updated = orig
            val loomRx = Regex("""id\s+(['"])(?:net\.fabricmc\.fabric-loom-remap|fabric-loom)\1\s+version\s+(['"])[^'"]+\2""")
            if (loomRx.containsMatchIn(updated)) {
                val before = loomRx.find(updated)!!.value
                updated = loomRx.replace(updated, "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'")
                changes.add(Change(buildFile, 1, "Switch to unobfuscated $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION", before, "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'", Confidence.HIGH, "fabric.h2.loom-plugin"))
                accepted.add("fabric.h2.loom-plugin")
            }
            for ((rx, rep) in listOf(
                Regex("""(?m)^sourceCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""(?m)^targetCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.sourceCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.targetCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""options\.release\s*=\s*21\b""") to "options.release = $TARGET_JAVA",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Upgrade Java release to $TARGET_JAVA for Fabric 26.1.2", before.trim(), rep.trim(), Confidence.HIGH, "fabric.h2.java-release"))
                    accepted.add("fabric.h2.java-release")
                }
            }
            for ((rx, key) in listOf(
                Regex("""(?m)^([ \t]+)sourceCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "sourceCompatibility",
                Regex("""(?m)^([ \t]+)targetCompatibility\s*=\s*JavaVersion\.VERSION_21""") to "targetCompatibility",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value.trim()
                    updated = rx.replace(updated) { m -> "${m.groupValues[1]}$key = JavaVersion.VERSION_$TARGET_JAVA" }
                    changes.add(Change(buildFile, 1, "Upgrade Java release to $TARGET_JAVA for Fabric 26.1.2", before, "$key = JavaVersion.VERSION_$TARGET_JAVA", Confidence.HIGH, "fabric.h2.java-release"))
                    accepted.add("fabric.h2.java-release")
                }
            }
            // Gradle 9 compatibility: archivesBaseName -> base.archivesName
            val abnAssign = Regex("""(?m)^(\s*)archivesBaseName\s*=\s*(.+?)\s*$""")
            if (abnAssign.containsMatchIn(updated)) {
                val before = abnAssign.find(updated)!!.value
                updated = abnAssign.replace(updated) { m ->
                    "${m.groupValues[1]}base { archivesName = ${m.groupValues[2]} }"
                }
                changes.add(Change(buildFile, 1, "Replace deprecated archivesBaseName assignment with base.archivesName (Gradle 9)", before.trim(), "base { archivesName = ... }", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            if (updated.contains("project.archivesBaseName")) {
                updated = updated.replace("project.archivesBaseName", "base.archivesName.get()")
                changes.add(Change(buildFile, 1, "Replace project.archivesBaseName with base.archivesName.get() (Gradle 9)", "project.archivesBaseName", "base.archivesName.get()", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            if (Regex("""\bartifactId\s*=\s*archivesBaseName\b""").containsMatchIn(updated)) {
                updated = updated.replace(Regex("""\bartifactId\s*=\s*archivesBaseName\b"""), "artifactId = base.archivesName.get()")
                changes.add(Change(buildFile, 1, "Replace artifactId = archivesBaseName with base.archivesName.get() (Gradle 9)", "artifactId = archivesBaseName", "artifactId = base.archivesName.get()", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            // Remove mappings line (unobfuscated 26.1.2 uses no mappings)
            val mappingsLineRx = Regex("""(?m)^\s*mappings\s+.*\r?\n""")
            if (mappingsLineRx.containsMatchIn(updated)) {
                updated = mappingsLineRx.replace(updated, "")
                changes.add(Change(buildFile, 1, "Remove mappings declaration for unobfuscated 26.1.2", "mappings ...", "(removed)", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            // Remove loom { mixin { useLegacyMixinAp... } } block if present
            val legacyMixinBlockRx = Regex("""(?ms)\r?\n?loom\s*\{\s*mixin\s*\{[^}]*useLegacyMixinAp[^}]*\}\s*\}\s*""")
            if (legacyMixinBlockRx.containsMatchIn(updated)) {
                updated = legacyMixinBlockRx.replace(updated, "\n")
                changes.add(Change(buildFile, 1, "Remove legacy Mixin AP/refmap block for unobfuscated 26.1.2", "loom { mixin { ... } }", "(removed)", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            // Convert modImplementation / modApi / modCompileOnly / modRuntimeOnly -> standard configs
            val configRenames = listOf(
                Regex("""\bmodImplementation\b""") to "implementation",
                Regex("""\bmodApi\b""") to "api",
                Regex("""\bmodCompileOnly\b""") to "compileOnly",
                Regex("""\bmodRuntimeOnly\b""") to "runtimeOnly",
                Regex("""\bartifact\(remapJar\)""") to "artifact(jar)",
                Regex("""\bbuiltBy\s+remapJar\b""") to "builtBy jar",
                Regex("""\bbuiltBy\s+remapSourcesJar\b""") to "builtBy sourcesJar",
            )
            for ((rx, rep) in configRenames) {
                if (rx.containsMatchIn(updated)) {
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Migrate Loom remapping config/task to unobfuscated equivalent: $rep", rx.pattern, rep, Confidence.HIGH, "fabric.h2.unobf-configs"))
                    accepted.add("fabric.h2.unobf-configs")
                }
            }
            // Retarget Maven coordinates (e.g., jei-1.21.1-fabric -> jei-26.1.2-fabric)
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRx = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRx.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, rep)
                            changes.add(Change(buildFile, 1, "Retarget Maven artifact coordinate for $modId to 26.1.2", m.value, rep, Confidence.HIGH, "fabric.h2.dependency-coord"))
                            accepted.add("fabric.h2.dependency-coord")
                        }
                        continue
                    }
                    val tgt = sdk.targetModsById[modId] ?: continue
                    val rep = "${m.groupValues[1]}$newGroupArt:${tgt.version}${m.groupValues[1]}"
                    if (rep != m.value) {
                        updated = updated.replace(m.value, rep)
                        changes.add(Change(buildFile, 1, "Update dependency coordinate for $modId from 26.1.2 SDK lock", m.value, rep, Confidence.HIGH, "fabric.h2.dependency-coord"))
                        accepted.add("fabric.h2.dependency-coord")
                    }
                }
            }
            if (updated != orig && write) buildFile.writeText(updated)
        }

        // 5. fabric.mod.json depends: fabricloader, minecraft, java
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (deps != null) {
                var fmjChanged = false
                if (deps.containsKey("fabricloader")) {
                    val targetLoader = sdk.targetModsById["fabricloader"]?.version ?: "0.19.5"
                    val newRange = ">=$targetLoader"
                    if (deps["fabricloader"]?.jsonPrimitive?.content != newRange) {
                        deps["fabricloader"] = JsonPrimitive(newRange)
                        fmjChanged = true
                    }
                }
                val mcEl = deps["minecraft"]
                if (mcEl is JsonPrimitive && mcEl.isString) {
                    val oldMc = mcEl.content.trim()
                    val mcMatch = Regex("""^(~|\^|>=|=)?1\.21(?:\.1)?$""").matchEntire(oldMc)
                    if (mcMatch != null) {
                        val prefix = mcMatch.groupValues[1]
                        val newMc = "${prefix}26.1.2"
                        if (newMc != oldMc) {
                            deps["minecraft"] = JsonPrimitive(newMc)
                            fmjChanged = true
                        }
                    }
                }
                val javaEl = deps["java"]
                if (javaEl is JsonPrimitive && javaEl.isString) {
                    val oldJava = javaEl.content.trim()
                    if (oldJava in setOf(">=8", ">=16", ">=17", ">=21")) {
                        deps["java"] = JsonPrimitive(">=$TARGET_JAVA")
                        fmjChanged = true
                    }
                }
                if (fmjChanged) {
                    obj["depends"] = JsonObject(deps)
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                    changes.add(Change(fmj, 1, "Update fabric.mod.json depends (fabricloader, minecraft, java) for 26.1.2", "fabric.mod.json (1.21.1)", "fabric.mod.json (26.1.2)", Confidence.HIGH, "fabric.h2.fabric-mod-json"))
                    accepted.add("fabric.h2.fabric-mod-json")
                    if (write) fmj.writeText(rendered)
                }
            }
        }

        // 6. *.mixins.json compatibilityLevel -> JAVA_25 + register generated accessors
        val extraCommon = sdk.commonMixins(root)
        val extraClient = sdk.clientMixins(root)
        var attachedCommon = false
        var attachedClient = false
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val obj = Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
            var changed = false
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat != "JAVA_25") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_25")
                changed = true
            }
            if (decl.required && !attachedCommon && extraCommon.isNotEmpty() && obj.containsKey("mixins")) {
                val arr = (obj["mixins"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                for (s in extraCommon) if (s !in arr) { arr.add(s); changed = true }
                obj["mixins"] = buildJsonArray { arr.forEach { add(JsonPrimitive(it)) } }
                attachedCommon = true
            }
            if (decl.required && !attachedClient && extraClient.isNotEmpty() && obj.containsKey("client")) {
                val arr = (obj["client"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                for (s in extraClient) if (s !in arr) { arr.add(s); changed = true }
                obj["client"] = buildJsonArray { arr.forEach { add(JsonPrimitive(it)) } }
                attachedClient = true
            }
            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(Change(cfgPath, 1, "Update mixin config compatibilityLevel to JAVA_25 and register generated accessors", decl.configName, "JAVA_25", Confidence.HIGH, "fabric.h2.mixin-compat-level"))
                accepted.add("fabric.h2.mixin-compat-level")
                if (write) cfgPath.writeText(rendered)
            }
        }

        // 6b. Optional mixin guard plugin (for native 1.21.1 "required": false mixin configs without an existing "plugin")
        if (sdk.sdkPair != null) {
            val optParser = com.github.javaparser.JavaParser(
                com.github.javaparser.ParserConfiguration()
                    .setCharacterEncoding(java.nio.charset.StandardCharsets.UTF_8)
                    .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            )
            val optParsed = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (jf in info.allJavaFiles) {
                val res = optParser.parse(jf)
                if (res.isSuccessful && res.result.isPresent) optParsed[jf] = res.result.get()
            }
            val optAllTypes = Fabric2612AstResolver.collectProjectTypes(optParsed)
            val optTargetSolver = sdk.createTargetSolver(info)
            data class PlannedPlugin(
                val cfgPath: Path,
                val configName: String,
                val obj: MutableMap<String, kotlinx.serialization.json.JsonElement>,
                val mixinPkg: String,
                val pluginSimple: String,
                val pluginFqn: String,
                val pluginRel: String,
                val pluginPath: Path,
                val classToModId: Map<String, String>,
            )
            val candidates = mutableListOf<PlannedPlugin>()
            for (decl in info.mixinDeclarations) {
                if (decl.required) continue
                val cfgPath = decl.configPath ?: continue
                val mixinPkg = decl.packageName?.takeIf { it.isNotBlank() } ?: continue
                if (!cfgPath.isRegularFile()) continue
                val obj = Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
                if (obj.containsKey("plugin")) continue
                val mixinNames = (decl.commonMixins + decl.clientMixins + decl.serverMixins).distinct()
                if (mixinNames.isEmpty()) continue
                val classToModId = linkedMapOf<String, String>()
                var allProved = true
                for (mName in mixinNames) {
                    val mFqn = "$mixinPkg.$mName"
                    val td = optAllTypes[mFqn]
                    val cu = td?.findCompilationUnit()?.orElse(null)
                    if (td == null || cu == null) { allProved = false; break }
                    val r = Fabric2612AstResolver(cu, optAllTypes, emptyMap(), emptyMap(), emptyMap(), false, typeSolver = optTargetSolver)
                    val targets = r.resolveExactMixinTargets(td)
                    if (targets == null || targets.isEmpty()) { allProved = false; break }
                    val mixinOwners = linkedSetOf<String>()
                    for (t in targets) {
                        if (t in optAllTypes || t.replace('$', '.') in optAllTypes) {
                            allProved = false
                            break
                        }
                        val ownership = sdk.resolveOptionalModOwnership(t.replace('.', '/'))
                        if (ownership !is Fabric2612SdkContext.OptionalTargetOwnership.Unique) {
                            allProved = false
                            break
                        }
                        mixinOwners.add(ownership.modId)
                    }
                    if (!allProved || mixinOwners.size != 1) { allProved = false; break }
                    classToModId[mFqn] = mixinOwners.single()
                }
                if (!allProved || classToModId.isEmpty()) continue
                val baseName = decl.configName
                    .removeSuffix(".mixins.json")
                    .removeSuffix(".json")
                    .split(Regex("[^A-Za-z0-9]+"))
                    .filter { it.isNotEmpty() }
                    .joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }
                if (baseName.isEmpty() || !Character.isJavaIdentifierStart(baseName[0])) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.optional-mixin-guard",
                            cfgPath,
                            1,
                            "Cannot derive valid Java class name for optional mixin config '${decl.configName}'."
                        )
                    )
                    continue
                }
                val pluginSimple = "${baseName}OptionalMixinPlugin"
                val pluginFqn = "$mixinPkg.$pluginSimple"
                val pluginRel = pluginFqn.replace('.', '/') + ".java"
                val pluginPath = info.primaryJavaRoot.resolve(pluginRel)
                candidates.add(PlannedPlugin(cfgPath, decl.configName, obj, mixinPkg, pluginSimple, pluginFqn, pluginRel, pluginPath, classToModId))
            }
            fun hasExistingCollision(cand: PlannedPlugin): Boolean {
                if (optAllTypes.keys.any { it.equals(cand.pluginFqn, ignoreCase = true) }) return true
                if (generatedRelLower.contains(cand.pluginRel.replace('\\', '/').lowercase())) return true
                return info.javaRoots.any { rootDir ->
                    val p = rootDir.resolve(cand.pluginRel)
                    if (Files.exists(p)) return@any true
                    val parent = p.parent
                    if (parent != null && Files.isDirectory(parent)) {
                        Files.list(parent).use { s ->
                            s.anyMatch { it.fileName.toString().equals(p.fileName.toString(), ignoreCase = true) }
                        }
                    } else false
                }
            }
            fun escapeJava(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
            val byFqnLower = candidates.groupBy { it.pluginFqn.lowercase() }
            for (cand in candidates) {
                val crossConfigCollision = (byFqnLower[cand.pluginFqn.lowercase()]?.size ?: 0) > 1
                if (crossConfigCollision || hasExistingCollision(cand)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.optional-mixin-guard",
                            cand.cfgPath,
                            1,
                            "Generated optional mixin guard plugin '${cand.pluginFqn}' collides with existing or conflicting class '${cand.pluginRel}'; refusing to overwrite."
                        )
                    )
                    continue
                }
                val mapEntries = cand.classToModId.entries.joinToString(",\n        ") { (k, v) ->
                    "Map.entry(\"${escapeJava(k)}\", \"${escapeJava(v)}\")"
                }
                val pluginSrc = """package ${cand.mixinPkg};

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Generated guard plugin for optional mixin config `${cand.configName}`.
 * Applies each mixin ONLY when its owning optional mod is loaded (fails loudly if present and broken).
 */
public final class ${cand.pluginSimple} implements IMixinConfigPlugin {
    private static final Map<String, String> REQUIRED_MODS = Map.ofEntries(
        $mapEntries
    );

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String modId = REQUIRED_MODS.get(mixinClassName);
        return modId == null || FabricLoader.getInstance().isModLoaded(modId);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() { return null; }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
"""
                cand.obj["plugin"] = JsonPrimitive(cand.pluginFqn)
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(cand.obj)) + "\n"
                changes.add(Change(cand.cfgPath, 1, "Guard optional mixin config '${cand.configName}' with generated IMixinConfigPlugin", cand.configName, cand.pluginSimple, Confidence.HIGH, "fabric.h2.optional-mixin-guard"))
                changes.add(Change(cand.pluginPath, 1, "Generate optional mixin guard plugin ${cand.pluginSimple}", "(generated)", cand.pluginRel, Confidence.HIGH, "fabric.h2.optional-mixin-guard"))
                accepted.add("fabric.h2.optional-mixin-guard")
                if (write) {
                    Files.createDirectories(cand.pluginPath.parent)
                    cand.pluginPath.writeText(pluginSrc)
                    cand.cfgPath.writeText(rendered)
                }
            }
        }

        // 6c. Access widener migration (named -> official for unobfuscated Fabric 26.1.2 Loom 1.17.21)
        val awFiles = linkedSetOf<Path>()
        for (resRoot in info.resourceRoots) {
            if (!Files.isDirectory(resRoot)) continue
            Files.list(resRoot).use { s ->
                s.filter { it.isRegularFile() && it.fileName.toString().endsWith(".accesswidener") }
                    .forEach { awFiles.add(it) }
            }
        }
        val mappings = sdk.mappings
        fun mapAwClass(internal: String): String {
            val step1 = if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.YARN && mappings.isLoaded) {
                mappings.yarnToOfficialClassInternal[internal] ?: internal
            } else {
                internal
            }
            return Fabric2612Mappings.OFFICIAL_1211_TO_2612_INTERNAL[step1] ?: step1
        }
        for (awFile in awFiles) {
            val raw = awFile.readText()
            val nl = if (raw.contains("\r\n")) "\r\n" else "\n"
            val lines = raw.split(Regex("""\r?\n"""))
            if (lines.isEmpty()) continue
            val headerIdx = lines.indexOfFirst { it.isNotBlank() && !it.trimStart().startsWith("#") }
            if (headerIdx < 0) continue
            val headerTokens = lines[headerIdx].trim().split(Regex("""\s+"""))
            if (headerTokens.size != 3 || headerTokens[0] != "accessWidener" || headerTokens[1] !in setOf("v1", "v2")) {
                refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, headerIdx + 1, "Malformed access widener header: '${lines[headerIdx]}'."))
                continue
            }
            val origNs = headerTokens[2]
            if (origNs !in setOf("named", "official")) {
                refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, headerIdx + 1, "Unsupported access widener namespace '$origNs'; expected 'named' or 'official'."))
                continue
            }
            val outLines = mutableListOf<String>()
            var awChanged = false
            var awFailed = false
            for ((idx, line) in lines.withIndex()) {
                if (idx == headerIdx) {
                    if (origNs != "official") {
                        outLines.add("${headerTokens[0]}\t${headerTokens[1]}\tofficial")
                        awChanged = true
                    } else {
                        outLines.add(line)
                    }
                    continue
                }
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    outLines.add(line)
                    continue
                }
                val tokens = trimmed.split(Regex("""\s+"""))
                if (tokens.size < 3 || tokens[0] !in setOf("accessible", "extendable", "mutable", "transitive-accessible", "transitive-extendable", "transitive-mutable")) {
                    refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed access widener entry: '$trimmed'."))
                    awFailed = true
                    continue
                }
                when (tokens[1]) {
                    "class" -> {
                        if (tokens.size != 3) {
                            refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed class entry: '$trimmed'."))
                            awFailed = true
                            continue
                        }
                        val mappedClass = mapAwClass(tokens[2])
                        if (mappedClass != tokens[2]) awChanged = true
                        outLines.add("${tokens[0]}\tclass\t$mappedClass")
                    }
                    "field" -> {
                        if (tokens.size != 5) {
                            refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed field entry: '$trimmed'."))
                            awFailed = true
                            continue
                        }
                        val origOwner = tokens[2]
                        val origName = tokens[3]
                        val origDesc = tokens[4]
                        val mappedOwner = mapAwClass(origOwner)
                        val mappedDesc = mappings.remapInternalDescriptor(origDesc, ::mapAwClass)
                        val mappedName = if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.YARN && mappings.isLoaded) {
                            mappings.lookupFieldExact(origOwner, origName, origDesc)
                                ?: if (origOwner.startsWith("net/minecraft/") && origName.startsWith("field_")) {
                                    refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Cannot resolve Yarn access widener field '$origOwner.$origName:$origDesc'."))
                                    awFailed = true
                                    origName
                                } else origName
                        } else origName
                        if (mappedOwner != origOwner || mappedName != origName || mappedDesc != origDesc) awChanged = true
                        outLines.add("${tokens[0]}\tfield\t$mappedOwner\t$mappedName\t$mappedDesc")
                    }
                    "method" -> {
                        if (tokens.size != 5) {
                            refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed method entry: '$trimmed'."))
                            awFailed = true
                            continue
                        }
                        val origOwner = tokens[2]
                        val origName = tokens[3]
                        val origDesc = tokens[4]
                        val mappedOwner = mapAwClass(origOwner)
                        val mappedDesc = mappings.remapInternalDescriptor(origDesc, ::mapAwClass)
                        val mappedName = if (origName == "<init>" || origName == "<clinit>") {
                            origName
                        } else if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.YARN && mappings.isLoaded) {
                            mappings.lookupMethodExact(origOwner, origName, origDesc)
                                ?: if (origOwner.startsWith("net/minecraft/") && origName.startsWith("method_")) {
                                    refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Cannot resolve Yarn access widener method '$origOwner.$origName$origDesc'."))
                                    awFailed = true
                                    origName
                                } else origName
                        } else origName
                        if (mappedOwner != origOwner || mappedName != origName || mappedDesc != origDesc) awChanged = true
                        outLines.add("${tokens[0]}\tmethod\t$mappedOwner\t$mappedName\t$mappedDesc")
                    }
                    else -> {
                        refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Unknown access widener target kind '${tokens[1]}'."))
                        awFailed = true
                    }
                }
            }
            if (!awFailed && awChanged) {
                changes.add(Change(awFile, 1, "Migrate access widener namespace '$origNs' -> 'official' and remap symbols for 26.1.2", awFile.fileName.toString(), "official", Confidence.HIGH, "fabric.h2.access-widener"))
                accepted.add("fabric.h2.access-widener")
                if (write) awFile.writeText(outLines.joinToString(nl))
            }
        }

        // 7. Update pack.mcmeta to Minecraft 26.1.2 min_format/max_format arrays (resource=[84,0], data=[101,1])
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        val resourceFormat = buildJsonArray { add(JsonPrimitive(84)); add(JsonPrimitive(0)) }
        val dataFormat = buildJsonArray { add(JsonPrimitive(101)); add(JsonPrimitive(1)) }
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText()).jsonObject
            } catch (ex: Exception) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.pack-mcmeta",
                        metadata,
                        1,
                        "Invalid pack.mcmeta JSON: ${ex.message}"
                    )
                )
                continue
            }
            if ("overlays" in document) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.pack-mcmeta",
                        metadata,
                        1,
                        "Pack overlays require separately migrated format contracts: $metadata"
                    )
                )
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.pack-mcmeta",
                        metadata,
                        1,
                        "Missing 'pack' object in pack.mcmeta: $metadata"
                    )
                )
                continue
            }
            val minFormat = if (hasAssets || !hasData) resourceFormat else dataFormat
            val maxFormat = if (hasData) dataFormat else resourceFormat
            val migratedPack = JsonObject(
                pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") } +
                    mapOf("min_format" to minFormat, "max_format" to maxFormat)
            )
            val migrated = JsonObject(document + ("pack" to migratedPack))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Migrate pack.mcmeta format for Minecraft 26.1.2 (min_format=$minFormat, max_format=$maxFormat)",
                        "pack.mcmeta (1.21.1)",
                        "min_format=$minFormat max_format=$maxFormat",
                        Confidence.HIGH,
                        "fabric.h2.pack-mcmeta",
                    )
                )
                accepted.add("fabric.h2.pack-mcmeta")
                if (write) metadata.writeText(rendered)
            }
        }

        // 8. Generate 26.1.2 client item definitions (`assets/<ns>/items/<name>.json`) from 1.21.1 `models/item/*.json`
        val modIdForVisuals = info.modId?.takeIf { it.matches(Regex("[a-z0-9_.-]+")) } ?: "modporter"
        for (resRoot in info.resourceRoots) {
            val assetsDir = resRoot.resolve("assets")
            if (!Files.isDirectory(assetsDir)) continue
            val namespaces = Files.list(assetsDir).use { s -> s.filter { Files.isDirectory(it) }.toList() }
            for (nsDir in namespaces) {
                val ns = nsDir.fileName.toString()
                val modelsItemDir = nsDir.resolve("models/item")
                if (!Files.isDirectory(modelsItemDir)) continue
                val itemsDir = nsDir.resolve("items")
                val modelFiles = Files.list(modelsItemDir).use { s ->
                    s.filter { it.isRegularFile() && it.fileName.toString().endsWith(".json") }.sorted().toList()
                }
                // Collect models referenced solely as override sub-models so we don't emit spurious item definitions for them
                val overrideTargets = mutableSetOf<String>()
                val parsedModels = linkedMapOf<Path, JsonObject>()
                for (mf in modelFiles) {
                    val obj = runCatching { Json.parseToJsonElement(mf.readText()).jsonObject }.getOrNull() ?: continue
                    parsedModels[mf] = obj
                    val overrides = obj["overrides"] as? JsonArray ?: continue
                    for (ov in overrides) {
                        val m = (ov as? JsonObject)?.get("model")?.jsonPrimitive?.content ?: continue
                        overrideTargets.add(m)
                    }
                }
                for ((mf, obj) in parsedModels) {
                    val itemName = mf.fileName.toString().removeSuffix(".json")
                    val targetDef = itemsDir.resolve("$itemName.json")
                    if (Files.exists(targetDef)) continue
                    val fullModelId = "$ns:item/$itemName"
                    val overrides = obj["overrides"] as? JsonArray
                    if (overrides != null && overrides.isNotEmpty()) {
                        val predKeys = linkedSetOf<String>()
                        val entries = mutableListOf<Pair<Double, String>>()
                        var valid = true
                        for (ovEl in overrides) {
                            val ov = ovEl as? JsonObject
                            val pred = ov?.get("predicate") as? JsonObject
                            val targetModel = ov?.get("model")?.jsonPrimitive?.content
                            if (ov == null || pred == null || targetModel == null || pred.size != 1) {
                                valid = false
                                break
                            }
                            val (k, vEl) = pred.entries.single()
                            val threshold = (vEl as? JsonPrimitive)?.doubleOrNull
                            if (threshold == null) {
                                valid = false
                                break
                            }
                            predKeys.add(k)
                            entries.add(threshold to targetModel)
                        }
                        if (valid && predKeys.size == 1 && entries.isNotEmpty()) {
                            val predId = predKeys.single().let { if (it.contains(':')) it else "minecraft:$it" }
                            val defObj = buildJsonObject {
                                put("model", buildJsonObject {
                                    put("type", "minecraft:range_dispatch")
                                    put("property", "$modIdForVisuals:modporter_legacy_property")
                                    put("id", predId)
                                    put("fallback", buildJsonObject {
                                        put("type", "minecraft:model")
                                        put("model", fullModelId)
                                    })
                                    putJsonArray("entries") {
                                        for ((th, targetModel) in entries.sortedBy { it.first }) {
                                            add(buildJsonObject {
                                                put("threshold", th)
                                                put("model", buildJsonObject {
                                                    put("type", "minecraft:model")
                                                    put("model", targetModel)
                                                })
                                            })
                                        }
                                    }
                                })
                            }
                            val strippedModel = JsonObject(obj.filterKeys { it != "overrides" })
                            changes.add(Change(targetDef, 1, "Generate 26.1.2 client item range_dispatch definition from 1.21.1 model overrides", mf.fileName.toString(), "items/$itemName.json", Confidence.HIGH, "fabric.h2.client-item-models"))
                            changes.add(Change(mf, 1, "Remove obsolete 1.21.1 item model overrides migrated to items/$itemName.json", "overrides", "(migrated)", Confidence.HIGH, "fabric.h2.client-item-models"))
                            accepted.add("fabric.h2.client-item-models")
                            if (write) {
                                Files.createDirectories(targetDef.parent)
                                targetDef.writeText(prettyJson.encodeToString(JsonObject.serializer(), defObj) + "\n")
                                mf.writeText(prettyJson.encodeToString(JsonObject.serializer(), strippedModel) + "\n")
                            }
                        }
                    } else if (fullModelId !in overrideTargets) {
                        val defObj = buildJsonObject {
                            put("model", buildJsonObject {
                                put("type", "minecraft:model")
                                put("model", fullModelId)
                            })
                        }
                        changes.add(Change(targetDef, 1, "Generate 26.1.2 client item definition for $fullModelId", mf.fileName.toString(), "items/$itemName.json", Confidence.HIGH, "fabric.h2.client-item-models"))
                        accepted.add("fabric.h2.client-item-models")
                        if (write) {
                            Files.createDirectories(targetDef.parent)
                            targetDef.writeText(prettyJson.encodeToString(JsonObject.serializer(), defObj) + "\n")
                        }
                    }
                }
            }
        }

        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}

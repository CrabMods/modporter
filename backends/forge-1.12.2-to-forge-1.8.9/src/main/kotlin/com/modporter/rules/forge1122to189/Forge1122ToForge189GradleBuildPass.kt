package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.SourceMask
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import java.io.StringReader
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Properties
import kotlin.streams.toList

/**
 * Retargets Forge 1.12.2 Groovy builds (ForgeGradle 3.x or 2.3) to ForgeGradle 2.1
 * (`2.1-20211118.174922-42`) + Forge `1.8.9-11.15.1.2318-1.8.9` + `stable_22` mappings.
 * Guarantees `jar.finalizedBy('reobfJar')`, UTF-8 `JavaCompile`, Java 1.8 compatibility,
 * AT declaration preservation, and Gradle 2.14 wrapper pinning.
 *
 * Refuses Kotlin DSL (`build.gradle.kts` / `settings.gradle.kts`), `fg.deobf(...)`,
 * unmapped 3rd-party dependencies, and unmapped 3rd-party Maven repositories fail-closed
 * with zero pre-refusal disk mutations.
 */
internal class Forge1122ToForge189GradleBuildPass(
    private val sdkContext: Forge1122BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 -> 1.8.9 Gradle build migration"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        RULE_GRADLE_SDK,
        RULE_GRADLE_PROPERTIES,
        RULE_GRADLE_WRAPPER,
        RULE_GRADLE_KTS_REFUSAL,
        RULE_GRADLE_UNMAPPED_DEP,
        RULE_GRADLE_UNMAPPED_REPO,
    )

    companion object {
        const val RULE_GRADLE_SDK = "forge1122-189.gradle.forgegradle21"
        const val RULE_GRADLE_PROPERTIES = "forge1122-189.gradle.properties"
        const val RULE_GRADLE_WRAPPER = "forge1122-189.gradle.wrapper"
        const val RULE_GRADLE_KTS_REFUSAL = "forge1122-189.gradle.kts-unsupported"
        const val RULE_GRADLE_UNMAPPED_DEP = "forge1122-189.gradle.unmapped-dependency"
        const val RULE_GRADLE_UNMAPPED_REPO = "forge1122-189.gradle.unmapped-repository"

        const val TARGET_FORGE_VERSION = "1.8.9-11.15.1.2318-1.8.9"
        const val TARGET_FORGE_BUILD = "11.15.1.2318-1.8.9"
        const val TARGET_FORGE_GRADLE = "2.1-20211118.174922-42"
        const val TARGET_MAPPINGS = "stable_22"
        const val FORGE_MAVEN = "https://maven.minecraftforge.net"
        const val GRADLE_214_URL = "https\\://services.gradle.org/distributions/gradle-2.14-bin.zip"
        const val GRADLE_214_SHA256 = "993b4f33b652c689e9721917d8e021cab6bbd3eae81b39ab2fd46fdb19a928d5"

        private val ALLOWED_MAVEN_HOSTS = setOf(
            "maven.minecraftforge.net",
            "files.minecraftforge.net",
            "repo.maven.apache.org",
            "repo1.maven.org",
            "plugins.gradle.org",
            "libraries.minecraft.net",
            "oss.sonatype.org",
        )

        private val ALLOWED_PLUGINS_BLOCK_IDS = setOf(
            "java",
            "maven",
            "maven-publish",
            "eclipse",
            "idea",
            "signing",
            "distribution",
            "application",
            "groovy",
            "scala",
            "base",
            "forge",
            "net.minecraftforge.gradle",
            "net.minecraftforge.gradle.forge",
            "com.matthewprenger.cursegradle",
            "net.darkhax.curseforgegradle",
            "com.modrinth.minotaur",
            "com.jfrog.bintray",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir)
    override fun apply(projectDir: Path) = run(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path): PassResult {
        val staging = sdkContext.resetStagingFor(project)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val pendingWrites = linkedMapOf<Path, String>()

        for (ktsName in listOf("build.gradle.kts", "settings.gradle.kts")) {
            val ktsFile = project.resolve(ktsName)
            if (Files.isRegularFile(ktsFile)) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_GRADLE_KTS_REFUSAL,
                    Path.of(ktsName),
                    1,
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "Kotlin DSL '$ktsName' is not supported by ForgeGradle 2.1 on Gradle 2.14",
                )
            }
        }
        if (refusals.isNotEmpty()) {
            staging.markBlocked()
            return PassResult(name, emptyList(), refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val buildRel = Path.of("build.gradle")
        val buildFile = ProjectFileJournal.child(project, "build.gradle")
        if (Files.isRegularFile(buildFile)) {
            val before = staging.readUtf8(buildFile)
            val scriptState = ScriptInspectionState()
            inspectBuildAndAppliedScripts(project, buildFile, before, buildRel, refusals, hashSetOf(), scriptState)
            if (scriptState.hasThirdPartyDependencies) {
                refusals += scriptState.deferredRootRepoRefusals
            }
            if (refusals.isEmpty()) {
                val after = rewriteBuildGradle(before, stripSdkMaterializedFileTree = scriptState.hasSdkMaterializedLibsTree)
                if (after != before) {
                    changes += Change(
                        buildRel, 1,
                        "Retarget Forge 1.12.2 build.gradle to ForgeGradle $TARGET_FORGE_GRADLE / Forge $TARGET_FORGE_VERSION ($TARGET_MAPPINGS)",
                        "Forge 1.12.2",
                        "ForgeGradle:$TARGET_FORGE_GRADLE / $TARGET_FORGE_VERSION",
                        Confidence.HIGH,
                        RULE_GRADLE_SDK,
                    )
                    pendingWrites[buildFile] = after
                }
            }
        }

        val propFiles = Files.list(project).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".properties") && Files.isRegularFile(ProjectFileJournal.checked(it)) }
                .sorted()
                .toList()
        }
        for (propFile in propFiles) {
            val before = staging.readUtf8(propFile)
            val after = rewriteProperties(before)
            if (after != before) {
                changes += Change(
                    project.relativize(propFile), 1,
                    "Update Minecraft/Forge/mapping properties to 1.8.9",
                    "1.12.2", "1.8.9", Confidence.HIGH, RULE_GRADLE_PROPERTIES,
                )
                pendingWrites[propFile] = after
            }
        }

        val wrapperProps = ProjectFileJournal.child(project, "gradle/wrapper/gradle-wrapper.properties")
        if (Files.isRegularFile(wrapperProps)) {
            val before = staging.readUtf8(wrapperProps)
            val after = rewriteWrapperProperties(before)
            if (after != before) {
                changes += Change(
                    Path.of("gradle/wrapper/gradle-wrapper.properties"), 1,
                    "Pin Gradle wrapper to 2.14 for ForgeGradle 2.1",
                    "gradle-wrapper.properties", "gradle-2.14-bin.zip", Confidence.HIGH, RULE_GRADLE_WRAPPER,
                )
                pendingWrites[wrapperProps] = after
            }
        }

        // Cross-pass atomic staging: stage in memory only; ValidationPass.apply() flushes once if all passes succeed.
        if (refusals.isEmpty()) {
            for ((path, content) in pendingWrites) {
                staging.stageWrite(path, content)
            }
        } else {
            staging.markBlocked()
        }

        return PassResult(
            name,
            if (refusals.isEmpty()) changes else emptyList(),
            refusals = refusals,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private class ScriptInspectionState {
        var hasThirdPartyDependencies: Boolean = false
        var hasSdkMaterializedLibsTree: Boolean = false
        val deferredRootRepoRefusals: MutableList<RuleRefusal> = mutableListOf()
    }

    private val sourceSdkJarSha256s: Set<String> by lazy {
        val pair = sdkContext.sdkPair ?: return@lazy emptySet()
        (listOf(pair.source) + pair.sourceClasspath)
            .filter { Files.isRegularFile(it) }
            .map { sha256Hex(it) }
            .toSet()
    }

    private fun sha256Hex(path: Path): String {
        val md = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun inspectBuildAndAppliedScripts(
        project: Path,
        scriptFile: Path,
        source: String,
        relPath: Path,
        refusals: MutableList<RuleRefusal>,
        visited: MutableSet<Path>,
        state: ScriptInspectionState,
    ) {
        val canonical = ProjectFileJournal.checked(scriptFile)
        if (!visited.add(canonical)) return
        inspectUnsupportedDependenciesAndRepos(project, source, relPath, refusals, state)

        // Recursively inspect local `apply from: '<relative>.gradle'` scripts inside the project root
        val uncommented = SourceMask.mask(source, literals = false)
        val projectReal = ProjectFileJournal.checked(project)
        val localApplyRe = Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]([^'"]+\.gradle)['"]""")
        for (m in localApplyRe.findAll(uncommented)) {
            val target = m.groupValues[1]
            if (target.startsWith("http://") || target.startsWith("https://")) continue
            val resolvedReal = ProjectFileJournal.child(canonical.parent, target)
            require(resolvedReal.startsWith(projectReal)) { "Script outside project" }
            if (!Files.isRegularFile(resolvedReal)) continue
            val childRel = projectReal.relativize(resolvedReal)
            val childSrc = sdkContext.stagingFor(project).readUtf8(resolvedReal)
            inspectBuildAndAppliedScripts(project, resolvedReal, childSrc, childRel, refusals, visited, state)
        }
    }

    private fun inspectUnsupportedDependenciesAndRepos(
        project: Path,
        source: String,
        buildRel: Path,
        refusals: MutableList<RuleRefusal>,
        state: ScriptInspectionState,
    ) {
        val uncommented = SourceMask.mask(source, literals = false)

        // 0. Refuse unsupported/unmapped plugins in both `apply plugin: '...'` and `plugins { id '...' }`
        for (match in Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"]([^'"]+)['"]""").findAll(uncommented)) {
            val pid = match.groupValues[1]
            if (pid !in ALLOWED_PLUGINS_BLOCK_IDS) {
                val line = source.take(match.range.first).count { it == '\n' } + 1
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_GRADLE_UNMAPPED_DEP,
                    buildRel,
                    line,
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "Build plugin '$pid' is not supported by the Forge 1.8.9 ForgeGradle 2.1 target",
                )
            }
        }
        val pluginsBlockSpan = findBlockSpan(uncommented, Regex("""(?m)^[ \t]*plugins[ \t]*\{"""))
        if (pluginsBlockSpan != null) {
            val pText = uncommented.substring(pluginsBlockSpan.first, pluginsBlockSpan.last + 1)
            val pStartLine = source.take(pluginsBlockSpan.first).count { it == '\n' } + 1
            val idRe = Regex("""\bid\s*\(?[ \t]*['"]([^'"]+)['"][ \t]*\)?""")
            for (pm in idRe.findAll(pText)) {
                val pid = pm.groupValues[1]
                if (pid !in ALLOWED_PLUGINS_BLOCK_IDS) {
                    val line = pStartLine + pText.take(pm.range.first).count { it == '\n' }
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_GRADLE_UNMAPPED_DEP,
                        buildRel,
                        line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmapped Gradle plugin '$pid' in plugins { ... } cannot be resolved in offline ForgeGradle 2.1 builds",
                    )
                }
            }
        }

        // 0b. Refuse non-Java-8 Gradle toolchains (ForgeGradle 2.1 requires JDK 8)
        for (tm in Regex("""\bJavaLanguageVersion\.of\s*\(\s*(\d+)\s*\)""").findAll(uncommented)) {
            val ver = tm.groupValues[1]
            if (ver != "8") {
                val line = source.take(tm.range.first).count { it == '\n' } + 1
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_GRADLE_UNMAPPED_DEP,
                    buildRel,
                    line,
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "Java toolchain version $ver is incompatible with ForgeGradle 2.1 (JDK 8 required)",
                )
            }
        }

        // 0c. Refuse Gradle 4.9+ Task Configuration Avoidance APIs (`tasks.register` / `tasks.named`) absent in Gradle 2.14
        for (tm in Regex("""\btasks\.(register|named)\s*\(""").findAll(uncommented)) {
            val line = source.take(tm.range.first).count { it == '\n' } + 1
            refusals += Forge1122BackportNameResolution.refusal(
                RULE_GRADLE_UNMAPPED_DEP,
                buildRel,
                line,
                RefusalCategory.UNSUPPORTED_LOADER_API,
                "Gradle 4.9+ task configuration API 'tasks.${tm.groupValues[1]}(...)' is unsupported on Gradle 2.14 (ForgeGradle 2.1)",
            )
        }

        // 1. Refuse fg.deobf(...) explicitly (never silently unwrap 1.12.2 coordinates onto 1.8.9)
        for (match in Regex("""\bfg\.deobf\s*\([^)]*\)""").findAll(uncommented)) {
            state.hasThirdPartyDependencies = true
            val line = source.take(match.range.first).count { it == '\n' } + 1
            refusals += Forge1122BackportNameResolution.refusal(
                RULE_GRADLE_UNMAPPED_DEP,
                buildRel,
                line,
                RefusalCategory.UNSUPPORTED_LOADER_API,
                "ForgeGradle 3 dependency '${match.value.trim()}' has no verified Forge 1.8.9 target artifact",
            )
        }

        // 2. Inspect top-level `dependencies { ... }` block (skip `buildscript { ... }`!)
        val buildscriptSpan = findBlockSpan(uncommented, Regex("""(?m)^[ \t]*buildscript[ \t]*\{"""))
        val publishingSpan = findBlockSpan(uncommented, Regex("""(?m)^[ \t]*publishing[ \t]*\{"""))
        val depBlockRe = Regex("""(?m)^[ \t]*dependencies[ \t]*\{""")
        for (depMatch in depBlockRe.findAll(uncommented)) {
            if (buildscriptSpan != null && depMatch.range.first in buildscriptSpan) continue
            val span = findBlockSpanFromOpen(uncommented, depMatch.range.last) ?: continue
            val blockText = uncommented.substring(depMatch.range.last + 1, span.last)
            val blockStartLine = source.take(depMatch.range.last + 1).count { it == '\n' } + 1
            val depStmtRe = Regex(
                """(?m)^[ \t]*(compile|implementation|api|compileOnly|runtimeOnly|runtime|provided|deobfCompile|deobfProvided|shadow|shade|embed|testCompile|testImplementation|testRuntime|testRuntimeOnly|testCompileOnly)\b(.*)$"""
            )
            for (stmt in depStmtRe.findAll(blockText)) {
                val cfg = stmt.groupValues[1]
                val rhs = stmt.groupValues[2].trim()
                if (rhs.isEmpty()) continue
                val hasMavenCoord = Regex("""['"][^'":\s]+:[^'":\s]+(?::[^'"]*)?['"]""").containsMatchIn(rhs) ||
                    (Regex("""\bgroup\s*:""").containsMatchIn(rhs) && Regex("""\bname\s*:""").containsMatchIn(rhs))
                val hasExplicitFiles = Regex("""\bfiles\s*\(""").containsMatchIn(rhs)
                val hasPopulatedFileTree = if (Regex("""\bfileTree\s*\(""").containsMatchIn(rhs)) {
                    val dirMatch = Regex("""\bdir\s*:\s*['"]([^'"]+)['"]""").find(rhs)
                        ?: Regex("""\bfileTree\s*\(\s*['"]([^'"]+)['"]""").find(rhs)
                    if (dirMatch == null) {
                        true
                    } else {
                        val dirPath = ProjectFileJournal.child(project, dirMatch.groupValues[1])
                        if (!Files.isDirectory(dirPath)) {
                            false
                        } else {
                            val archives = Files.walk(dirPath).use { stream ->
                                stream.filter { p ->
                                    Files.isRegularFile(ProjectFileJournal.checked(p)) && (p.fileName.toString().endsWith(".jar") || p.fileName.toString().endsWith(".zip"))
                                }.toList()
                            }
                            val nonSdkArchives = archives.filter { sha256Hex(it) !in sourceSdkJarSha256s }
                            if (archives.isNotEmpty() && nonSdkArchives.isEmpty()) {
                                state.hasSdkMaterializedLibsTree = true
                            }
                            nonSdkArchives.isNotEmpty()
                        }
                    }
                } else {
                    false
                }
                if (hasMavenCoord || hasExplicitFiles || hasPopulatedFileTree) {
                    state.hasThirdPartyDependencies = true
                    val line = blockStartLine + blockText.take(stmt.range.first).count { it == '\n' }
                    val detail = if (hasMavenCoord) {
                        "Unmapped 3rd-party dependency '$cfg $rhs' has no verified Forge 1.8.9 coordinate"
                    } else {
                        "Local binary dependency '$cfg $rhs' has no verified Forge 1.8.9 target artifact"
                    }
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_GRADLE_UNMAPPED_DEP,
                        buildRel,
                        line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        detail,
                    )
                }
            }
        }

        // 3. Inspect top-level `repositories { ... }` for unmapped 3rd-party Maven hosts
        // (Skip `buildscript { ... }` and `publishing { ... }` publish targets; defer root `build.gradle`
        //  repos until project dependencies are known so strictly unused 3rd-party repos can be stripped cleanly.)
        val isRootBuild = buildRel == Path.of("build.gradle")
        val repoBlockRe = Regex("""(?m)^[ \t]*repositories[ \t]*\{""")
        for (repoMatch in repoBlockRe.findAll(uncommented)) {
            if (buildscriptSpan != null && repoMatch.range.first in buildscriptSpan) continue
            if (publishingSpan != null && repoMatch.range.first in publishingSpan) continue
            val span = findBlockSpanFromOpen(uncommented, repoMatch.range.last) ?: continue
            val blockText = uncommented.substring(repoMatch.range.last + 1, span.last)
            val blockStartLine = source.take(repoMatch.range.last + 1).count { it == '\n' } + 1
            val urlRe = Regex("""url\s*=?\s*['"](https?://([^/'":\s]+)[^'"]*)['"]""")
            for (um in urlRe.findAll(blockText)) {
                val fullUrl = um.groupValues[1]
                val host = um.groupValues[2].lowercase()
                if (host !in ALLOWED_MAVEN_HOSTS) {
                    val line = blockStartLine + blockText.take(um.range.first).count { it == '\n' }
                    val ref = Forge1122BackportNameResolution.refusal(
                        RULE_GRADLE_UNMAPPED_REPO,
                        buildRel,
                        line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmapped 3rd-party Maven repository '$fullUrl' is not verified for offline Forge 1.8.9 builds",
                    )
                    if (isRootBuild) state.deferredRootRepoRefusals += ref else refusals += ref
                }
            }
        }

        // 4. Refuse unknown remote `apply from: 'http...'` scripts (allow only known optional secrets/publishing scripts stripped in rewrite)
        val remoteApplyRe = Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"](https?://[^'"]+)['"]""")
        for (rm in remoteApplyRe.findAll(uncommented)) {
            val url = rm.groupValues[1]
            val lower = url.lowercase()
            val isOptionalPublishingScript = lower.endsWith("/secrets.gradle") ||
                lower.endsWith("/curseforge.gradle") ||
                lower.endsWith("/publishing.gradle")
            if (!isOptionalPublishingScript) {
                val line = source.take(rm.range.first).count { it == '\n' } + 1
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_GRADLE_UNMAPPED_REPO,
                    buildRel,
                    line,
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "Remote Gradle script '$url' cannot be resolved in offline Forge 1.8.9 builds",
                )
            }
        }
    }

    private fun findBlockSpan(text: String, headerRe: Regex): IntRange? {
        val m = headerRe.find(text) ?: return null
        return findBlockSpanFromOpen(text, m.range.last)
    }

    private fun findBlockSpanFromOpen(text: String, openBraceIdx: Int): IntRange? {
        var depth = 1
        var idx = openBraceIdx + 1
        while (idx < text.length && depth > 0) {
            when (text[idx]) {
                '{' -> depth++
                '}' -> depth--
            }
            idx++
        }
        return if (depth == 0) openBraceIdx until idx else null
    }

    internal fun rewriteBuildGradle(source: String, stripSdkMaterializedFileTree: Boolean = false): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source

        // 1. Update ForgeGradle classpath (supports FG3, FG2.3, and JitPack FG2.1 forks like com.github.*:ForgeGradle:*)
        text = text.replace(
            Regex("""classpath\s+(['"])(?:net\.minecraftforge\.gradle|com\.github\.[^'"]+):ForgeGradle:[^'"]+\1"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:$TARGET_FORGE_GRADLE'",
        )
        text = text.replace(
            Regex("""classpath\s+group\s*:\s*['"]net\.minecraftforge\.gradle['"]\s*,\s*name\s*:\s*['"]ForgeGradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:$TARGET_FORGE_GRADLE'",
        )
        text = text.replace(
            Regex("""url\s*=?\s*(['"])https?://(?:files|maven)\.minecraftforge\.net(?:/maven)?/?\1"""),
            "url = '$FORGE_MAVEN'",
        )
        // Gradle 2.14 predates RepositoryHandler.gradlePluginPortal() (added in Gradle 4.4)
        text = text.replace(
            Regex("""\bgradlePluginPortal\s*\(\s*\)"""),
            "maven { url = 'https://plugins.gradle.org/m2/' }",
        )

        // 2. Replace FG3 plugin `apply plugin: 'net.minecraftforge.gradle'` with FG 2.1 plugin
        text = text.replace(
            Regex("""apply\s+plugin\s*:\s*(['"])net\.minecraftforge\.gradle\1"""),
            "apply plugin: 'net.minecraftforge.gradle.forge'",
        )
        val pluginsBlockRe = Regex("""(?m)^[ \t]*plugins\s*\{[^}]*net\.minecraftforge\.gradle[^}]*\}[ \t]*\r?\n?""")
        if (pluginsBlockRe.containsMatchIn(text)) {
            text = pluginsBlockRe.replace(text, "apply plugin: 'net.minecraftforge.gradle.forge'$nl")
        }

        // 2b. Strip optional remote mod-publishing Gradle plugins/blocks & remote secrets scripts so offline builds succeed
        text = text.replace(
            Regex("""(?m)^[ \t]*classpath\s+[^\r\n]*['"][^'"]*(?:com\.matthewprenger:CurseGradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|com\.jfrog\.bintray\.gradle:gradle-bintray-plugin)[^'"]*['"][^\r\n]*\r?\n?"""),
            "",
        )
        text = text.replace(
            Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|com\.jfrog\.bintray)['"][^\r\n]*\r?\n?"""),
            "",
        )
        text = text.replace(
            Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*com\.matthewprenger\.cursegradle\.CurseGradlePlugin[^\r\n]*\r?\n?"""),
            "",
        )
        text = text.replace(
            Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|com\.jfrog\.bintray)['"][ \t]*\)?(?:\s+version\s+['"][^'"]+['"])?[^\r\n]*\r?\n?"""),
            "",
        )
        text = text.replace(Regex("""(?m)^[ \t]*plugins\s*\{\s*\}[ \t]*\r?\n?"""), "")
        text = text.replace(
            Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]https?://[^'"]*/(?:secrets|curseforge|publishing)\.gradle['"][^\r\n]*\r?\n?"""),
            "",
        )
        text = stripTopLevelBlock(text, "curseforge")
        text = stripTopLevelBlock(text, "modrinth")
        text = stripTopLevelBlock(text, "bintray")
        text = stripTopLevelBlock(text, "publishing")
        text = stripUnusedThirdPartyMavenRepos(text)
        text = text.replace(Regex("""(?m)^[ \t]*tasks\.(?:curseforge|modrinth|bintray)\b[^\r\n]*\r?\n?"""), "")
        text = deferEagerGitExecTasks(text, nl)

        // 3. Rewrite `minecraft { ... }` block cleanly for FG 2.1, lowering FG3 `accessTransformer` to FG 2.1 `FMLAT` manifest
        val (mcRewritten, extractedAtFiles) = rewriteMinecraftBlock(text, nl)
        text = mcRewritten
        if (extractedAtFiles.isNotEmpty() && "'FMLAT'" !in SourceMask.mask(text, literals = false) && "\"FMLAT\"" !in SourceMask.mask(text, literals = false)) {
            val fmlatVal = extractedAtFiles.joinToString(" ")
            text = text.trimEnd() + "${nl}${nl}jar {${nl}    manifest {${nl}        attributes 'FMLAT': '$fmlatVal'${nl}    }${nl}}${nl}"
        }

        // Scoped `mcversion` literal in processResources (`inputs.property "mcversion", '1.12.2'` / `'mcversion': '1.12.2'`)
        text = Regex("""((?:inputs\.property\s+['"]mcversion['"]\s*,\s*|['"]mcversion['"]\s*:\s*))(['"])1\.12(?:\.2)?\2""")
            .replace(text) { m -> "${m.groupValues[1]}${m.groupValues[2]}1.8.9${m.groupValues[2]}" }

        // 4. Strip ONLY the Forge 1.12.2 SDK dependency line (and forward-materialized 1.12.2 SDK fileTree if verified SHA-256 match)
        text = text.replace(
            Regex("""(?m)^[ \t]*minecraft\s*\(?[ \t]*['"]net\.minecraftforge:forge:[^'"]+['"][ \t]*\)?[ \t]*\r?\n?"""),
            "",
        )
        if (stripSdkMaterializedFileTree) {
            text = text.replace(
                Regex("""(?m)^[ \t]*(?:compile|implementation|compileOnly|runtimeOnly|runtime)\s+fileTree\s*\([^\r\n]*\)[ \t]*\r?\n?"""),
                "",
            )
        }

        // 5. Remove Gradle 5+/FG3-only DSL statements that Gradle 2.14 cannot parse
        text = text.replace(
            Regex("""(?m)^[ \t]*java\.toolchain\.languageVersion\s*=[^\r\n]*\r?\n?"""),
            "",
        )
        text = stripFg3SourceSetMergeBlocks(text)
        // ForgeGradle 2.1 already creates a built-in `sourceJar` task; configure it instead of re-declaring it
        text = text.replace(
            Regex("""(?m)^([ \t]*)task[ \t]+sourceJar[ \t]*\(\s*type\s*:\s*Jar\s*\)[ \t]*\{"""),
            "$1sourceJar {",
        )
        text = text.replace(Regex("""\barchiveClassifier\.set\s*\(([^)]+)\)"""), "classifier = $1")
        text = text.replace(Regex("""\barchiveBaseName\.set\s*\(([^)]+)\)"""), "baseName = $1")
        text = text.replace(Regex("""\barchiveClassifier\s*="""), "classifier =")
        text = text.replace(Regex("""\barchiveBaseName\s*="""), "baseName =")

        // Scoped archivesBaseName suffix rewrite ONLY (never global blind 1.12.2 -> 1.8.9 replacement)
        text = Regex("""(?m)^([ \t]*archivesBaseName[ \t]*=[ \t]*['"][^'"]+)-1\.12(?:\.2)?(['"][ \t]*)$""")
            .replace(text) { m -> "${m.groupValues[1]}-1.8.9${m.groupValues[2]}" }

        // 6. Ensure Java 1.8 compatibility
        text = text.replace(
            Regex("""((?:sourceCompatibility|targetCompatibility)(?:\s*=\s*(?:sourceCompatibility|targetCompatibility))*\s*=\s*)(?:['"]?1\.[67]['"]?|JavaVersion\.VERSION_1_[67])"""),
            "$1'1.8'",
        )
        if ("sourceCompatibility" !in SourceMask.mask(text)) {
            text = text.replace(
                "apply plugin: 'net.minecraftforge.gradle.forge'",
                "apply plugin: 'net.minecraftforge.gradle.forge'${nl}sourceCompatibility = targetCompatibility = '1.8'",
            )
        }

        // 7. Always ensure UTF-8 JavaCompile encoding
        if ("options.encoding" !in SourceMask.mask(text, literals = false)) {
            text = text.trimEnd() + "${nl}${nl}tasks.withType(JavaCompile) { options.encoding = 'UTF-8' }${nl}"
        }

        // 8. Always ensure `jar.finalizedBy('reobfJar')`
        if (!Regex("""finalizedBy\s*\(\s*['"]reobfJar['"]\s*\)""").containsMatchIn(SourceMask.mask(text, literals = false))) {
            text = text.trimEnd() + "${nl}jar.finalizedBy('reobfJar')${nl}"
        }

        return text
    }

    private fun stripTopLevelBlock(source: String, blockName: String): String {
        var text = source
        val headerRe = Regex("""(?m)^[ \t]*$blockName[ \t]*\{""")
        while (true) {
            val masked = SourceMask.mask(text)
            val m = headerRe.find(masked) ?: break
            val span = findBlockSpanFromOpen(masked, m.range.last) ?: break
            var end = span.last + 1
            while (end < text.length && (text[end] == ' ' || text[end] == '\t')) end++
            if (end < text.length && text[end] == '\r') end++
            if (end < text.length && text[end] == '\n') end++
            text = text.substring(0, m.range.first) + text.substring(end)
        }
        return text
    }

    /**
     * Strips strictly unused non-allowlisted `maven { ... }` blocks from top-level `repositories { ... }`
     * (never inside `buildscript { ... }`). Invoked only after validation confirms zero 3rd-party dependencies.
     */
    private fun stripUnusedThirdPartyMavenRepos(source: String): String {
        var text = source
        val urlRe = Regex("""url\s*=?\s*['"](https?://([^/'":\s]+)[^'"]*)['"]""")
        while (true) {
            val masked = SourceMask.mask(text, literals = false)
            val buildscriptSpan = findBlockSpan(masked, Regex("""(?m)^[ \t]*buildscript[ \t]*\{"""))
            val repoBlockRe = Regex("""(?m)^[ \t]*repositories[ \t]*\{""")
            var removedRange: IntRange? = null
            for (rm in repoBlockRe.findAll(masked)) {
                if (buildscriptSpan != null && rm.range.first in buildscriptSpan) continue
                val repoSpan = findBlockSpanFromOpen(masked, rm.range.last) ?: continue
                val repoBody = masked.substring(rm.range.last + 1, repoSpan.last)
                val mavenRe = Regex("""(?m)^[ \t]*maven[ \t]*\{""")
                for (mm in mavenRe.findAll(repoBody)) {
                    val absStart = rm.range.last + 1 + mm.range.first
                    val absOpen = rm.range.last + 1 + mm.range.last
                    val mSpan = findBlockSpanFromOpen(masked, absOpen) ?: continue
                    val mText = masked.substring(absOpen + 1, mSpan.last)
                    val hasUnmapped = urlRe.findAll(mText).any { it.groupValues[2].lowercase() !in ALLOWED_MAVEN_HOSTS }
                    if (hasUnmapped) {
                        var end = mSpan.last + 1
                        while (end < text.length && (text[end] == ' ' || text[end] == '\t')) end++
                        if (end < text.length && text[end] == '\r') end++
                        if (end < text.length && text[end] == '\n') end++
                        removedRange = absStart until end
                        break
                    }
                }
                if (removedRange != null) break
            }
            if (removedRange == null) break
            text = text.substring(0, removedRange.first) + text.substring(removedRange.last + 1)
        }
        return text
    }

    /**
     * Wraps configuration-time `task foo() { ... exec { commandLine 'git', ... } }` bodies (missing `doLast`)
     * into `doLast { ... }` so exported projects without `.git` do not crash Gradle 2.14 during configuration.
     */
    private fun deferEagerGitExecTasks(source: String, nl: String): String {
        val masked = SourceMask.mask(source, literals = false)
        val taskHeaderRe = Regex("""(?m)^[ \t]*task[ \t]+[A-Za-z_][A-Za-z0-9_]*[ \t]*(?:\([ \t]*\))?[ \t]*\{""")
        val replacements = mutableListOf<Pair<IntRange, String>>()
        for (m in taskHeaderRe.findAll(masked)) {
            val span = findBlockSpanFromOpen(masked, m.range.last) ?: continue
            val bodyMasked = masked.substring(m.range.last + 1, span.last)
            if ("doLast" in bodyMasked || "doFirst" in bodyMasked) continue
            val hasGitExec = Regex("""\bcommandLine\b[^\r\n]*['"]git['"]""").containsMatchIn(bodyMasked)
            if (!hasGitExec) continue
            val header = source.substring(m.range.first, m.range.last + 1)
            val rawBody = source.substring(m.range.last + 1, span.last)
            val wrapped = "$header${nl}    doLast {$rawBody    }${nl}}"
            replacements += (m.range.first..span.last) to wrapped
        }
        if (replacements.isEmpty()) return source
        var result = source
        for ((range, rep) in replacements.sortedByDescending { it.first.first }) {
            result = result.substring(0, range.first) + rep + result.substring(range.last + 1)
        }
        return result
    }

    /** Match complete MDK assignments. Never consume a surrounding block or its other declarations. */
    internal fun stripFg3SourceSetMergeBlocks(source: String): String {
        val doc = GradleDslParser.parse(source, GradleDslDialect.GROOVY)
        require(doc.diagnostics.isEmpty()) { "Cannot prove Gradle source set scope" }
        val edits = mutableListOf<GradleDslTextEdit>()
        fun remove(stmt: GradleDslStatement) {
            edits.add(GradleDslTextEdit(stmt.startOffset, stmt.endOffset, ""))
        }
        fun GradleDslStatement.matches(target: String, value: String): Boolean =
            trailingBlock == null && assignmentTarget == target &&
                tokens.dropWhile { it.text != "=" }.drop(1).joinToString("") { it.text } == value

        for (owner in doc.topLevelBlocks) {
            if (owner.closureParameters.isNotEmpty()) continue
            val statements = owner.statements
            when (owner.qualifiedHeader) {
                "sourceSets.all", "sourceSets.each" -> {
                    for (stmt in statements) {
                        if (stmt.matches("it.output.resourcesDir", "it.output.classesDirs.getFiles().iterator().next()") ||
                            stmt.matches("output.resourcesDir", "java.outputDir")) remove(stmt)
                    }
                    // The three statements share one local. Reject additional uses before removing its definition.
                    for ((idx, declaration) in statements.withIndex()) {
                        if (declaration.trailingBlock != null) continue
                        val tokens = declaration.tokens.map { it.text }
                        if (tokens.take(9) != listOf("def", "dir", "=", "layout", ".", "buildDirectory", ".", "file", "(")) continue
                        if (tokens.drop(10) != listOf(")", ".", "get", "(", ")", ".", "asFile")) continue
                        if (tokens[9] !in setOf("\"sourcesSets/\$it.name\"", "\"sourceSets/\$it.name\"")) continue
                        if (statements.getOrNull(idx + 1)?.matches("it.output.resourcesDir", "dir") != true ||
                            statements.getOrNull(idx + 2)?.matches("it.java.outputDir", "dir") != true) continue
                        require(statements.indices.none { other ->
                            other !in idx..idx + 2 && Regex("""\bdir\b""").containsMatchIn(statements[other].rawText)
                        }) { "MDK output directory is also used by another declaration" }
                        statements.subList(idx, idx + 3).forEach(::remove)
                    }
                }
                "sourceSets", "sourceSets.main" -> {
                    val main = if (owner.qualifiedHeader == "sourceSets.main") listOf(owner)
                        else owner.childBlocks.filter { it.qualifiedHeader == "main" && it.closureParameters.isEmpty() }
                    for (block in main) {
                        block.statements.filter { it.matches("output.resourcesDir", "java.outputDir") }.forEach(::remove)
                    }
                }
            }
        }
        return GradleDslParser.applyEdits(source, edits)
    }

    private fun rewriteMinecraftBlock(source: String, nl: String): Pair<String, List<String>> {
        val masked = SourceMask.mask(source)
        val mcMatch = Regex("""(?m)^[ \t]*minecraft[ \t]*\{""").find(masked)
            ?: return source to emptyList()
        val span = findBlockSpanFromOpen(masked, mcMatch.range.last) ?: return source to emptyList()
        val body = source.substring(mcMatch.range.last + 1, span.last)

        // Preserve FG 2.1 directives (`replace`, `replaceIn`, `makeObfSourceJar`); lower FG3 `accessTransformer`
        // to FG 2.1 `FMLAT` manifest entries since FG 2.1 `ForgeExtension` has no `accessTransformer` property.
        val preserved = mutableListOf<String>()
        val atFiles = mutableListOf<String>()
        val atPathRe = Regex("""['"]([^'"]+\.cfg)['"]""")
        for (rawLine in body.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("replace ") || trimmed.startsWith("replace(") ||
                trimmed.startsWith("replaceIn ") || trimmed.startsWith("replaceIn(") ||
                trimmed.startsWith("makeObfSourceJar")
            ) {
                preserved += "    $trimmed"
            } else if (trimmed.startsWith("at ") || trimmed.startsWith("at(") || trimmed.startsWith("at=") || trimmed.startsWith("at =") ||
                trimmed.startsWith("accessTransformer")
            ) {
                atPathRe.find(trimmed)?.let { m ->
                    atFiles += m.groupValues[1].substringAfterLast('/').substringAfterLast('\\')
                }
            }
        }
        val lines = mutableListOf(
            "minecraft {",
            "    version = '$TARGET_FORGE_VERSION'",
            "    mappings = '$TARGET_MAPPINGS'",
            "    runDir = 'run'",
        )
        lines.addAll(preserved)
        lines.add("}")
        val replacement = lines.joinToString(nl)
        return (source.substring(0, mcMatch.range.first) + replacement + source.substring(span.last + 1)) to atFiles.distinct()
    }

    internal fun rewriteProperties(source: String): String {
        var text = source
        text = Regex("""(?m)^([ \t]*(?:minecraft_version|minecraftVersion|mc_version|mcVersion|mcversion)[ \t]*[=:][ \t]*)1\.12(?:\.2)?([ \t]*)$""")
            .replace(text) { m -> "${m.groupValues[1]}1.8.9${m.groupValues[2]}" }
        text = Regex("""(?m)^([ \t]*(?:forge_version|forgeVersion|forgeversion)[ \t]*[=:][ \t]*)(?:1\.12\.2-)?14\.23\.\d+\.\d+([ \t]*)$""")
            .replace(text) { m -> "${m.groupValues[1]}$TARGET_FORGE_BUILD${m.groupValues[2]}" }
        text = Regex("""(?m)^([ \t]*(?:mappings_version|mapping_version|mappings|mcp_mappings)[ \t]*[=:][ \t]*)(?:snapshot|stable)_[^\r\n]+$""")
            .replace(text) { m -> "${m.groupValues[1]}$TARGET_MAPPINGS" }
        return text
    }

    internal fun rewriteWrapperProperties(source: String): String {
        val props = Properties().apply { load(StringReader(source)) }
        val url = props.getProperty("distributionUrl").orEmpty()
        if ("gradle-2.14-bin.zip" in url && props.getProperty("distributionSha256Sum") == GRADLE_214_SHA256) {
            return source
        }
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source
        val urlRe = Regex("""(?m)^[ \t]*distributionUrl[ \t]*[=:][^\r\n]*""")
        val shaRe = Regex("""(?m)^[ \t]*distributionSha256Sum[ \t]*[=:][^\r\n]*""")
        text = if (urlRe.containsMatchIn(text)) {
            urlRe.replace(text, "distributionUrl=$GRADLE_214_URL")
        } else {
            text.trimEnd() + "${nl}distributionUrl=$GRADLE_214_URL$nl"
        }
        text = if (shaRe.containsMatchIn(text)) {
            shaRe.replace(text, "distributionSha256Sum=$GRADLE_214_SHA256")
        } else {
            text.trimEnd() + "${nl}distributionSha256Sum=$GRADLE_214_SHA256$nl"
        }
        return text
    }
}

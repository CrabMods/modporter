package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.SourceMask
import com.modporter.registry.SdkPair
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Retargets Forge 1.8.9 Groovy builds (or creates one for gradle-less layouts) to ForgeGradle 3.0.197 + 1.12.2-14.23.5.2860. */
internal class Forge189To1122GradleBuildPass(private val sdkPair: SdkPair? = null) : ProjectScopedPass {
    override val name = "Forge 1.8.9 -> 1.12.2 Gradle build migration"
    override val order = 110

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val buildRel = Path.of("build.gradle")
        val buildFile = project.resolve(buildRel)

        if (Files.exists(project.resolve("build.gradle.kts"))) {
            return PassResult(name, emptyList(), listOf("Kotlin DSL build.gradle.kts is not supported on ForgeGradle 3"))
        }

        if (!Files.isRegularFile(buildFile)) {
            val synthesized = synthesizeFlatBuild(project)
            changes += Change(buildRel, 1, "Generate ForgeGradle 3 build.gradle for gradle-less project", "", "ForgeGradle:3.+",
                Confidence.HIGH, "forge189-1122-gradle-synthesize")
            val wrapperUpdated = ensureWrapper(project, apply, changes)
            val libsStaged = stageLibraries(project, apply, changes)
            if (apply) {
                Files.writeString(buildFile, synthesized, StandardCharsets.UTF_8)
                Files.deleteIfExists(project.resolve(".settings"))
            }
            val all = if (libsStaged.isNotEmpty() && !synthesized.contains("fileTree(dir: 'libs'")) {
                if (apply) Files.writeString(buildFile, synthesized + "\ndependencies {\n    compile fileTree(dir: 'libs', include: ['*.jar'])\n}\n", StandardCharsets.UTF_8)
                changes
            } else changes
            return PassResult(name, all + wrapperUpdated, errors)
        }

        val before = Files.readString(buildFile)
        var after = rewriteBuildGradle(before, project)
        if (after != before) {
            changes += Change(buildRel, 1, "Upgrade ForgeGradle 2.x build to ForgeGradle 3.0.197 / Forge 1.12.2-14.23.5.2860",
                "ForgeGradle:2.x", "ForgeGradle:3.+", Confidence.HIGH, "forge189-1122-gradle-sdk")
        }

        // Update any root *.properties files (build.properties, gradle.properties, mod.properties, etc.)
        val propFiles = Files.list(project).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".properties") }
                .sorted()
                .toList()
        }
        for (propFile in propFiles) {
            val propName = propFile.fileName.toString()
            val propBefore = Files.readString(propFile)
            val propAfter = rewriteProperties(propBefore)
            if (propAfter != propBefore) {
                changes += Change(Path.of(propName), 1, "Update Minecraft/Forge properties to 1.12.2",
                    "1.8.9", "1.12.2", Confidence.HIGH, "forge189-1122-build-properties")
                if (apply) Files.writeString(propFile, propAfter, StandardCharsets.UTF_8)
            }
        }

        val libs = stageLibraries(project, apply, changes)
        val hasLibsFileTree = Regex("""fileTree\s*\([^)]*['"]libs['"]""").containsMatchIn(SourceMask.mask(after))
        if (libs.isNotEmpty() && !hasLibsFileTree) {
            after += "\ndependencies {\n    compile fileTree(dir: 'libs', include: ['*.jar'])\n}\n"
        }

        val wrapperChanges = ensureWrapper(project, apply, changes)
        if (apply && after != before) {
            Files.writeString(buildFile, after, StandardCharsets.UTF_8)
        }
        return PassResult(name, changes + wrapperChanges, errors)
    }

    internal fun rewriteBuildGradle(source: String, project: Path? = null): String {
        if ("net.minecraftforge.gradle:ForgeGradle:3." in source && "1.12.2-$TARGET_FORGE_VERSION" in source) {
            return source
        }
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source

        // 1. Update ForgeGradle classpath and maven repo URL
        text = text.replace(
            Regex("""classpath\s+['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"]"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:3.+'"
        )
        text = text.replace(
            Regex("""url\s*=?\s*['"]https?://files\.minecraftforge\.net/maven/?['"]"""),
            "url = '$FORGE_MAVEN'"
        )
        // jcenter() may fail offline or be unnecessary when mavenCentral is present; keep mavenCentral alongside
        if ("mavenCentral()" !in text) {
            text = text.replace("repositories {", "repositories {\n        mavenCentral()")
        }

        // 2. Replace FG2 plugin with FG3 plugin
        text = text.replace(
            Regex("""apply\s+plugin\s*:\s*['"]net\.minecraftforge\.gradle\.forge['"]"""),
            "apply plugin: 'net.minecraftforge.gradle'"
        )
        text = text.replace(
            Regex("""(?m)^[ \t]*plugins\s*\{[^}]*net\.minecraftforge\.gradle\.forge[^}]*\}[ \t]*\r?\n?"""),
            ""
        )
        val maskedForIde = SourceMask.mask(text)
        if (Regex("""(?m)^\s*idea\s*\{""").containsMatchIn(maskedForIde) && "plugin: 'idea'" !in text && "plugin: \"idea\"" !in text) {
            text = text.replace("apply plugin: 'net.minecraftforge.gradle'", "apply plugin: 'net.minecraftforge.gradle'${nl}apply plugin: 'idea'")
        }
        if (Regex("""(?m)^\s*eclipse\s*\{""").containsMatchIn(maskedForIde) && "plugin: 'eclipse'" !in text && "plugin: \"eclipse\"" !in text) {
            text = text.replace("apply plugin: 'net.minecraftforge.gradle'", "apply plugin: 'net.minecraftforge.gradle'${nl}apply plugin: 'eclipse'")
        }
        if (Regex("""\bsourceJar\b""").containsMatchIn(maskedForIde) && !Regex("""\btask\s+sourceJar\b""").containsMatchIn(maskedForIde)) {
            val sourceJarTask = "task sourceJar(type: Jar) {${nl}    classifier = 'sources'${nl}    from sourceSets.main.allSource${nl}}${nl}"
            val artifactsMatch = Regex("""(?m)^\s*artifacts\s*\{""").find(text)
            text = if (artifactsMatch != null) {
                text.substring(0, artifactsMatch.range.first) + sourceJarTask + text.substring(artifactsMatch.range.first)
            } else {
                text.replace("apply plugin: 'net.minecraftforge.gradle'", "apply plugin: 'net.minecraftforge.gradle'${nl}$sourceJarTask")
            }
        }

        // 3. Rewrite minecraft { ... } block: keep mappings/runs cleanly, remove FG2-only version/runDir/replace/replaceIn
        val replaceRules = mutableListOf<Pair<String, String>>()
        val replaceInFiles = mutableListOf<String>()
        Regex("""(?m)^[ \t]*replace\s+(['"])([^'"]+)\1\s*,\s*(.+?)\s*$""").findAll(text).forEach {
            replaceRules += it.groupValues[2] to it.groupValues[3].trim()
        }
        Regex("""(?m)^[ \t]*replaceIn\s+(['"])([^'"]+)\1\s*$""").findAll(text).forEach {
            replaceInFiles += it.groupValues[2]
        }

        text = rewriteMinecraftBlock(text, nl)

        // 4. Add minecraft dependency in dependencies { ... }
        text = addMinecraftDependency(text, nl)

        // 5. Fix FG2 project.minecraft.version references in processResources / archivesBaseName / etc.
        text = text.replace(Regex("""\bproject\.minecraft\.version\b"""), "'1.12.2'")
        text = text.replace(Regex("""\bminecraft\.version\b"""), "'1.12.2'")
        text = text.replace(Regex("""from\s*\(\s*(['"])build/classes/main\1\s*\)"""), "from(sourceSets.main.output)")
        text = text.replace("1.8.9", "1.12.2")
        text = text.replace(Regex("""11\.15\.1\.\d+"""), TARGET_FORGE_VERSION)

        // 6. Java 1.8 source/target compatibility & UTF-8 encoding
        text = text.replace(
            Regex("""((?:sourceCompatibility|targetCompatibility)(?:\s*=\s*(?:sourceCompatibility|targetCompatibility))*\s*=\s*)(?:['"]?1\.[67]['"]?|JavaVersion\.VERSION_1_[67])"""),
            "${'$'}1'1.8'"
        )
        if ("sourceCompatibility" !in text) {
            text = text.replace(
                "apply plugin: 'net.minecraftforge.gradle'",
                "apply plugin: 'net.minecraftforge.gradle'${nl}sourceCompatibility = targetCompatibility = compileJava.sourceCompatibility = compileJava.targetCompatibility = '1.8'"
            )
        }
        if ("options.encoding" !in text) {
            text += "${nl}tasks.withType(JavaCompile) { options.encoding = 'UTF-8' }${nl}"
        }

        // 7. Token replacements from legacy FG2 minecraft.replace/replaceIn
        if (replaceRules.isNotEmpty()) {
            text += buildReplaceTaskBlock(replaceRules, replaceInFiles, nl)
        }

        // 7.5 Compile bundled API stubs (`src/api/java` or `api` sourceSet) against Forge/compile libs for `main` without shipping them in jar
        val maskedForApi = SourceMask.mask(text)
        val hasApiBlock = Regex("""(?m)^\s*api\s*\{""").containsMatchIn(maskedForApi)
        val hasDefaultApiDir = project != null && Files.isDirectory(project.resolve("src/api/java"))
        if ((hasApiBlock || hasDefaultApiDir) && "sourceSets.api.output" !in text) {
            val apiSrcLine = if (hasApiBlock) "" else "${nl}        java { srcDir 'src/api/java' }"
            text += """
                |
                |sourceSets {
                |    api {$apiSrcLine
                |        compileClasspath += configurations.compile + (configurations.findByName('minecraft') ?: files())
                |    }
                |    main {
                |        compileClasspath += sourceSets.api.output
                |    }
                |}
                |compileJava.dependsOn(compileApiJava)
            """.trimMargin().replace("\n", nl) + nl
        }

        // 8. Reobfuscate jar in FG3
        if ("reobfJar" !in text) {
            text += "${nl}jar.finalizedBy('reobfJar')${nl}"
        }
        return text
    }

    private fun rewriteMinecraftBlock(text: String, nl: String): String {
        val header = Regex("""(?m)^minecraft\s*\{""").find(SourceMask.mask(text)) ?: return text
        var depth = 1
        var i = header.range.last + 1
        while (i < text.length && depth > 0) {
            when (text[i]) { '{' -> depth++; '}' -> depth-- }
            i++
        }
        if (depth != 0) return text
        val inner = text.substring(header.range.last + 1, i - 1)
        val filteredLines = inner.lines().filterNot { raw ->
            val trimmed = raw.trim()
            trimmed.startsWith("version ") || trimmed.startsWith("version=") ||
                trimmed.startsWith("runDir ") || trimmed.startsWith("runDir=") ||
                trimmed.startsWith("mappings ") || trimmed.startsWith("mappings=") ||
                trimmed.startsWith("replace ") || trimmed.startsWith("replaceIn ") ||
                trimmed.startsWith("makeObfSourceJar") || trimmed.startsWith("useDepAts")
        }.joinToString(nl)
        val replacement = buildString {
            append("minecraft {").append(nl)
            append("    mappings channel: 'snapshot', version: '$TARGET_MAPPINGS'").append(nl)
            if (filteredLines.isNotBlank()) append(filteredLines).append(nl)
            append("}")
        }
        return text.replaceRange(header.range.first, i, replacement)
    }

    private fun addMinecraftDependency(text: String, nl: String): String {
        if ("'net.minecraftforge:forge:" in text || "\"net.minecraftforge:forge:" in text) return text
        val depBlock = Regex("""(?m)^dependencies\s*\{""").find(SourceMask.mask(text))
        return if (depBlock != null) {
            val pos = depBlock.range.last + 1
            text.substring(0, pos) + "${nl}    minecraft 'net.minecraftforge:forge:1.12.2-$TARGET_FORGE_VERSION'" + text.substring(pos)
        } else {
            text + "${nl}dependencies {${nl}    minecraft 'net.minecraftforge:forge:1.12.2-$TARGET_FORGE_VERSION'${nl}}${nl}"
        }
    }

    private fun buildReplaceTaskBlock(rules: List<Pair<String, String>>, targets: List<String>, nl: String): String {
        fun check(varName: String) =
            if (targets.isEmpty()) "true" else targets.joinToString(" || ") { "$varName.name == '$it'" }
        val excludeCheck = check("it")
        val copyCheck = check("f")
        val replacements = rules.joinToString(nl) { (token, value) ->
            "                    content = content.replace('$token', ($value).toString())"
        }
        return """
            |
            |def modporterReplacedSrc = file("${'$'}buildDir/modporter-replaced-src")
            |task modporterPrepareReplacedSources {
            |    def origSrc = sourceSets.main.java
            |    inputs.files origSrc
            |    outputs.dir modporterReplacedSrc
            |    doLast {
            |        delete modporterReplacedSrc
            |        copy {
            |            from(sourceSets.main.java)
            |            into modporterReplacedSrc
            |            exclude {
            |                !it.isDirectory() && ($excludeCheck)
            |            }
            |        }
            |        sourceSets.main.java.each { f ->
            |            if (f.name.endsWith('.java')) {
            |                if ($copyCheck) {
            |                    def root = sourceSets.main.java.srcDirs.find { f.toPath().startsWith(it.toPath()) }
            |                    if (root != null) {
            |                        def rel = root.toPath().relativize(f.toPath()).toString()
            |                        def out = new File(modporterReplacedSrc, rel)
            |                        out.parentFile.mkdirs()
            |                        def content = f.getText('UTF-8')
            |$replacements
            |                        out.setText(content, 'UTF-8')
            |                    }
            |                }
            |            }
            |        }
            |    }
            |}
            |compileJava {
            |    dependsOn modporterPrepareReplacedSources
            |    source = fileTree(modporterReplacedSrc)
            |}
        """.trimMargin().replace("\n", nl) + nl
    }

    private fun rewriteProperties(props: String): String =
        props
            .replace(Regex("""(?m)^([ \t]*(?:mc_version|mcversion|minecraft_version|minecraftVersion)[ \t]*[=:][ \t]*)1\.8\.9([ \t]*\r?$)"""), "${'$'}11.12.2${'$'}2")
            .replace(Regex("""(?m)^([ \t]*(?:forge_version|forgeversion|forgeVersion)[ \t]*[=:][ \t]*)[\d.]+([ \t]*\r?$)"""), "${'$'}1$TARGET_FORGE_VERSION${'$'}2")

    private fun synthesizeFlatBuild(project: Path): String {
        val javaDirs = Forge189JavaLayout.sourceRoots(project, includeTests = false, resources = false)
            .filter { Files.isDirectory(project.resolve(it)) }
            .ifEmpty { listOf("src/main/java") }
        val resDirs = Forge189JavaLayout.sourceRoots(project, includeTests = false, resources = true)
            .filter { Files.isDirectory(project.resolve(it)) }
            .ifEmpty { listOf("src/main/resources") }
        val javaList = javaDirs.joinToString(", ") { "'$it'" }
        val resList = resDirs.joinToString(", ") { "'$it'" }
        return """
            |buildscript {
            |    repositories {
            |        maven { url = '$FORGE_MAVEN' }
            |        mavenCentral()
            |    }
            |    dependencies {
            |        classpath 'net.minecraftforge.gradle:ForgeGradle:3.+'
            |    }
            |}
            |apply plugin: 'net.minecraftforge.gradle'
            |
            |version = '1.0.0'
            |group = 'com.modporter.ported'
            |archivesBaseName = '${project.fileName.toString().lowercase().replace(Regex("[^a-z0-9_-]"), "-")}'
            |sourceCompatibility = targetCompatibility = compileJava.sourceCompatibility = compileJava.targetCompatibility = '1.8'
            |
            |minecraft {
            |    mappings channel: 'snapshot', version: '$TARGET_MAPPINGS'
            |}
            |
            |sourceSets {
            |    main {
            |        java { srcDirs = [$javaList] }
            |        resources { srcDirs = [$resList] }
            |    }
            |}
            |
            |dependencies {
            |    minecraft 'net.minecraftforge:forge:1.12.2-$TARGET_FORGE_VERSION'
            |}
            |
            |tasks.withType(JavaCompile) { options.encoding = 'UTF-8' }
            |jar.finalizedBy('reobfJar')
            |
        """.trimMargin()
    }

    private fun ensureWrapper(project: Path, apply: Boolean, changes: MutableList<Change>): List<Change> {
        val wrapperRel = Path.of("gradle", "wrapper", "gradle-wrapper.properties")
        val wrapper = project.resolve(wrapperRel)
        val content = """
            |distributionBase=GRADLE_USER_HOME
            |distributionPath=wrapper/dists
            |zipStoreBase=GRADLE_USER_HOME
            |zipStorePath=wrapper/dists
            |distributionUrl=https\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip
            |
        """.trimMargin()
        val before = if (Files.isRegularFile(wrapper)) Files.readString(wrapper) else null
        if (before != null && "gradle-$TARGET_GRADLE_VERSION-" in before) return emptyList()
        if (apply) {
            Files.createDirectories(wrapper.parent)
            Files.writeString(wrapper, content, StandardCharsets.UTF_8)
        }
        return listOf(Change(wrapperRel, 1, "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION for ForgeGradle 3",
            before.orEmpty().trim().take(80), "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "forge189-1122-gradle-wrapper"))
    }

    private fun stageLibraries(project: Path, apply: Boolean, changes: MutableList<Change>): List<Path> {
        val targetLibs = sdkPair?.targetClasspath.orEmpty().filter { Files.isRegularFile(it) }
        if (targetLibs.isEmpty()) return emptyList()
        val libsDir = project.resolve("libs")
        if (apply) Files.createDirectories(libsDir)
        for (jar in targetLibs) {
            val dest = libsDir.resolve(jar.fileName.toString())
            changes += Change(project.relativize(dest), 1, "Stage target classpath library", "", jar.fileName.toString(),
                Confidence.HIGH, "forge189-1122-target-library")
            if (apply) Files.copy(jar, dest, StandardCopyOption.REPLACE_EXISTING)
        }
        return targetLibs
    }

    companion object {
        const val TARGET_FORGE_VERSION = "14.23.5.2860"
        const val TARGET_MAPPINGS = "20171003-1.12"
        const val TARGET_GRADLE_VERSION = "4.9"
        const val FORGE_MAVEN = "https://maven.minecraftforge.net/"
    }
}

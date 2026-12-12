package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Explicitly fail for custom/unproved build layouts; never silently invent dependencies. */
internal class Forge1710To189GradleBuildPass(private val sdkPair: com.modporter.registry.SdkPair? = null) : ProjectScopedPass {
    override val name = "Legacy ForgeGradle 2.1 SDK migration"
    override val order = 110

    // Srg2Source requires a class mapping for every file in a mapped package. Package-private
    // accessors supplied by the project have no vanilla mapping. Only add missing identities.
    private fun packageExtensionMappings(project: Path, build: String): String? {
        if ("modporterPackageMappings" in build) return null
        val packages = Regex("""(?m)^\s*package\s+(net\.minecraft(?:\.[A-Za-z_]\w*)*)\s*;""")
        val names = Forge1710To189JavaLayout.javaFiles(project).mapNotNull { file ->
            val text = Files.readString(file, Charsets.ISO_8859_1)
            if (!text.contains("net.minecraft")) return@mapNotNull null
            val pkg = packages.find(SourceMask.mask(text))?.groupValues?.get(1) ?: return@mapNotNull null
            val name = file.fileName.toString().removeSuffix(".java")
            if (!name.matches(Regex("""[A-Za-z_][\w$]*"""))) return@mapNotNull null
            pkg.replace('.', '/') + "/" + name
        }.distinct().sorted()
        if (names.isEmpty()) return null
        val entries = names.joinToString(", ") { "'$it'" }
        return "\n" + """
            def modporterPackageMappings = file(new File(buildDir, 'modporter-package-extensions.srg'))
            task modporterMapPackageExtensions(dependsOn: genSrgs) {
                inputs.file { genSrgs.mcpToSrg }
                inputs.property 'classes', [$entries]
                outputs.file modporterPackageMappings
                doLast {
                    def existing = new HashSet()
                    genSrgs.mcpToSrg.eachLine('UTF-8') { line ->
                        if (line.startsWith('CL: ')) existing.add(line.tokenize()[1])
                    }
                    modporterPackageMappings.withWriter('UTF-8') { writer ->
                        [$entries].each { owner ->
                            if (!existing.contains(owner)) writer.println('CL: ' + owner + ' ' + owner)
                        }
                    }
                }
            }
            tasks.withType(net.minecraftforge.gradle.tasks.ApplyS2STask) {
                dependsOn modporterMapPackageExtensions
                addSrg(modporterPackageMappings)
            }
        """.trimIndent() + "\n"
    }

    internal fun scalaBuildStep(project: Path, build: String): String? {
        if ("modporterCompileScala" in build) return null
        val roots = Forge1710To189JavaLayout.scalaRoots(project, build)
        if (roots.isEmpty()) return null
        val uncommented = SourceMask.mask(build, literals = false)
        if (Regex("""\bapply\s+plugin\s*:\s*['"]scala['"]|\b(?:ScalaCompile|compileScala)\b""")
                .containsMatchIn(uncommented)) return null
        val paths = roots.joinToString(", ") {
            val path = project.relativize(it).toString().replace('\\','/')
            require(path.matches(Regex("""[A-Za-z0-9_./ -]+"""))) { "Unsupported Scala root: $path" }
            "'$path'"
        }
        return "\n" + """
            def modporterScalaFiles = files([$paths].collect { folder ->
                fileTree(dir: folder, include: '**/*.scala')
            })
            def modporterScalaClasses = new File(buildDir, 'modporter/scala-classes')
            task modporterCompileScala(type: JavaExec, dependsOn: deobfMcMCP) {
                inputs.files modporterScalaFiles, sourceSets.main.compileClasspath
                outputs.dir modporterScalaClasses
                classpath = sourceSets.main.compileClasspath
                main = 'scala.tools.nsc.Main'
                maxHeapSize = '768m'
                doFirst {
                    modporterScalaClasses.mkdirs()
                    args '-encoding', 'UTF-8', '-target:jvm-1.6', '-classpath', classpath.asPath,
                        '-d', modporterScalaClasses.absolutePath
                    args modporterScalaFiles.files.sort().collect { it.absolutePath }
                }
            }
            compileJava.dependsOn modporterCompileScala
            compileJava.classpath += files(modporterScalaClasses)
            sourceSets.main.output.dir(modporterScalaClasses, builtBy: modporterCompileScala)
        """.trimIndent() + "\n"
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun libraries(property: String) = System.getProperty(property).orEmpty()
        .split(File.pathSeparatorChar).filter { it.isNotBlank() }.map { Path.of(it) }

    private fun run(project: Path, apply: Boolean): PassResult {
        val relative = Path.of("build.gradle")
        val file = project.resolve(relative)
        if (!Files.isRegularFile(file) || Files.exists(project.resolve("build.gradle.kts"))) {
            return PassResult(name, emptyList(), listOf("Expected a single ForgeGradle build.gradle"))
        }
        val before = Files.readString(file)
        val props = project.resolve("gradle.properties")
        val propText = if (Files.isRegularFile(props, LinkOption.NOFOLLOW_LINKS)) Files.readString(props) else ""
        val result = Forge1710To189GradleBuild.rewrite(before, propText) { name ->
            project.resolve(name).takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }?.let { Files.readString(it) }
        }
        result.unsupported?.let { return PassResult(name, emptyList(), listOf("$relative: $it")) }
        var after = result.source
        val wrapperRelative = Path.of("gradle", "wrapper", "gradle-wrapper.properties")
        val wrapper = project.resolve(wrapperRelative)
        val wrapperBefore = if (Files.isRegularFile(wrapper)) Files.readString(wrapper) else null
        val wrapperResult = wrapperBefore?.let { Forge1710To189GradleBuild.rewriteWrapper(it) }
        wrapperResult?.unsupported?.let { return PassResult(name, emptyList(), listOf("$wrapperRelative: $it")) }
        val changes = result.edits.map {
            Change(relative, it.line, "Pin Forge 1.8.9 build declaration", it.before, it.after,
                Confidence.HIGH, "forge1710-forge189-gradle-sdk")
        }.toMutableList()
        // Expanding mcmod.info and archive versions can still read the original project property
        // after minecraft.version itself has been pinned to the target SDK.
        val propOutput = Forge1710To189GradleBuild.minecraftProperties(propText, before)
        if (propOutput != propText) {
            changes += Change(project.relativize(props), 1, "Update the Minecraft version used by resource expansion",
                "1.7.10", "1.8.9", Confidence.HIGH, "forge1710-189-build-metadata-version")
        }
        val processor = try {
            LegacyMcpSourceHook.rewrite(project, after)
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf("$relative: ${e.message}"))
        }
        if (processor != null) {
            after = processor.build
            changes += Change(relative, 1, "Supply the source hook with the target ForgeGradle mapping outputs",
                "unpacked/conf", "genSrgs", Confidence.HIGH, "forge1710-189-source-mappings")
            if (processor.before != processor.after) {
                changes += Change(processor.script, 1, "Keep dictionary membership tests compatible with Python 3",
                    "dict.has_key", "dict.__contains__", Confidence.HIGH, "forge1710-189-source-hook-dictionary")
            }
        }
        val mappings = try {
            packageExtensionMappings(project, after)
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf("$relative: " + e.message))
        }
        if (mappings != null) {
            after += mappings
            changes += Change(relative, before.count { it == '\n' } + 1,
                "Retain project classes in game packages during ForgeGradle source remapping",
                "", mappings, Confidence.HIGH, "forge1710-189-package-extension-mappings")
        }
        val scalaStep = try {
            scalaBuildStep(project, after)
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf("$relative: " + e.message))
        }
        if (scalaStep != null) {
            after += scalaStep
            changes += Change(relative, before.count { it == '\n' } + 1, "Compile Scala sources before Java",
                "", scalaStep, Confidence.HIGH, "forge1710-189-scala-classes")
        }
        val bindings = try {
            LegacyGradleLibraries.plan(after, sdkPair?.sourceClasspath ?: libraries("modporter.legacy.sourceClasspath"),
                sdkPair?.targetClasspath ?: libraries("modporter.legacy.targetClasspath"))
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf("$relative: ${e.message}"))
        }
        for (binding in bindings.asReversed()) {
            after = after.replaceRange(binding.range, binding.after)
        }
        bindings.mapTo(changes) { binding ->
            Change(relative, binding.line, "Link the supplied target library from the generated project",
                binding.before, binding.after, Confidence.HIGH, "forge1710-189-target-library")
        }
        val api = project.resolve("src/api/java")
        val hasApi = Files.isDirectory(api) && Files.walk(api).use { paths -> paths.anyMatch { it.toString().endsWith(".java") } }
        if (hasApi) Forge1710To189GradleBuild.apiPackaging(after)?.let { edit ->
            after += edit.after
            changes += Change(relative, edit.line, "Package the api source set the mod links against", edit.before, edit.after,
                Confidence.HIGH, "forge1710-forge189-gradle-api-output")
        }
        wrapperResult?.edits?.mapTo(changes) {
            Change(wrapperRelative, it.line, "Use the target Forge MDK's Gradle wrapper", it.before, it.after,
                Confidence.HIGH, "forge1710-forge189-gradle-wrapper")
        }
        try {
            LegacyGradleLibraries.stage(project, bindings, apply)
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf("$relative: ${e.message}"))
        }
        if (apply && processor != null && processor.before != processor.after) {
            Files.writeString(project.resolve(processor.script), processor.after)
        }
        if (apply && propOutput != propText) Files.writeString(props, propOutput)
        if (apply && after != before) Files.writeString(file, after)
        if (apply && wrapperResult != null && wrapperResult.source != wrapperBefore) Files.writeString(wrapper, wrapperResult.source)
        return PassResult(name, changes)
    }
}

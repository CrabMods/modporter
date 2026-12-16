package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.registry.SdkPair
import java.io.File
import java.net.JarURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider

/**
 * Typed AST migration across paired Forge 1.8.9 -> 1.12.2 SDK jars.
 * Uses zero reflection: hidden/final SDK member access emits static Forge Access Transformers (`META-INF/modporter_at.cfg`).
 */
internal class Forge189To1122TypedApiPass(private val sdkPair: SdkPair? = null) : ProjectScopedPass {
    override val name = "Forge 1.8.9 -> 1.12.2 typed API migration"
    override val order = 117

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun classpath(property: String): List<Path> = System.getProperty(property).orEmpty()
        .split(File.pathSeparatorChar).filter { it.isNotBlank() }.map { Path.of(it) }.filter { Files.isRegularFile(it) }

    private fun bundledLibraries(project: Path): List<Path> {
        val folder = project.resolve("libs")
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.list(folder).use { entries ->
            entries.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar") }.sorted().toList()
        }
    }

    private fun bundledApi(project: Path, files: List<Path>, paired: Set<String>, renamed: (String) -> String): List<Path> {
        val root = project.resolve("src/api/java")
        return files.filter { file ->
            if (!file.startsWith(root)) return@filter false
            val pkg = PACKAGE.find(Files.readString(file))?.groupValues?.get(1) ?: return@filter false
            renamed("$pkg.${file.fileName.toString().removeSuffix(".java")}").substringBeforeLast('.', "") in paired
        }
    }

    private fun compileBundled(project: Path, sources: List<Path>, classpath: List<Path>): Path {
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: throw IllegalArgumentException("Pairing bundled API sources with their target release needs a JDK compiler")
        val output = Files.createTempDirectory("modporter-189-bundled-api")
        try {
            val diagnostics = DiagnosticCollector<JavaFileObject>()
            val sourceRoots = Forge189JavaLayout.sourceRoots(project, includeTests = false, resources = false)
                .map { project.resolve(it).toString() }.joinToString(File.pathSeparator)
            val ok = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8).use { manager ->
                val options = listOf(
                    "-proc:none", "-nowarn", "-g:none", "--release", "8", "-encoding", "UTF-8",
                    "-classpath", classpath.joinToString(File.pathSeparator),
                    "-sourcepath", sourceRoots,
                    "-d", output.toString()
                )
                compiler.getTask(null, manager, diagnostics, options, null, manager.getJavaFileObjectsFromPaths(sources)).call()
            }
            if (!ok) {
                val first = diagnostics.diagnostics.firstOrNull { it.kind == javax.tools.Diagnostic.Kind.ERROR }
                throw IllegalArgumentException("Bundled API sources do not compile against the source SDK: " +
                    "${first?.source?.name?.let { project.relativize(Path.of(it)) }}:${first?.lineNumber}: ${first?.getMessage(null)}")
            }
            val jar = Files.createTempFile("modporter-189-bundled-api", ".jar")
            jar.toFile().deleteOnExit()
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                Files.walk(output).use { tree ->
                    tree.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                        out.putNextEntry(ZipEntry(output.relativize(file).toString().replace('\\', '/')))
                        Files.copy(file, out)
                        out.closeEntry()
                    }
                }
            }
            return jar
        } finally {
            Files.walk(output).use { tree -> tree.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }

    private fun run(project: Path, apply: Boolean): PassResult {
        val sourceSdk = sdkPair?.source ?: System.getProperty("modporter.forge189.sourceSdk")?.let { Path.of(it) }
        val targetSdk = sdkPair?.target ?: System.getProperty("modporter.forge189.targetSdk")?.let { Path.of(it) }
        if (sourceSdk == null || targetSdk == null || !Files.isRegularFile(sourceSdk) || !Files.isRegularFile(targetSdk)) {
            return PassResult(name, emptyList(), listOf(
                "The Forge 1.8.9 -> 1.12.2 migration requires --sdk-lock with named 1.8.9 and 1.12.2 SDK jars"
            ))
        }
        val libraries = sdkPair?.sourceClasspath ?: classpath("modporter.forge189.sourceClasspath")
        val targetLibraries = sdkPair?.targetClasspath ?: classpath("modporter.forge189.targetClasspath")
        val renamed = { name: String ->
            table.packages.firstOrNull { name.startsWith(it.first) }?.let { it.second + name.removePrefix(it.first) } ?: name
        }
        val paired = Forge189SdkIndex.packages(targetLibraries)
        val all = Forge189JavaLayout.javaFiles(project, includeTests = true)
        val bundled = bundledApi(project, all, paired, renamed)
        val bundledJar = try {
            if (bundled.isEmpty()) null else compileBundled(project, bundled, listOf(sourceSdk) + libraries + bundledLibraries(project))
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf(e.message ?: "Bundled API sources do not compile"))
        }

        val result = try {
            val files = all - bundled.toSet()
            val sourceLibraries = libraries + listOfNotNull(bundledJar)
            val own = files.mapNotNullTo(HashSet()) { file ->
                val text = Files.readString(file)
                val pkg = PACKAGE.find(text)?.groupValues?.get(1)
                val simple = file.fileName.toString().removeSuffix(".java")
                if (pkg == null) simple else "$pkg.$simple"
            }
            val isOwn = { name: String -> name.substringBefore('$') in own }
            val sourcePackages = paired + table.entries
                .filter { it.kind in setOf("type", "superclass", "call", "get", "set", "new", "override") }
                .mapTo(HashSet()) { it.owner.substringBeforeLast('.', "") }
            val engine = Forge189TypedEngine(
                project, files,
                Forge189SdkIndex.combined(sourceSdk, sourceLibraries, sourcePackages, isOwn, renamed),
                Forge189SdkIndex.combined(targetSdk, targetLibraries, paired, isOwn),
                listOf(sourceSdk) + sourceLibraries + bundledLibraries(project),
                table, renames, { compat(it) }, compatIndex
            )
            engine.run()
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf(e.message ?: "Typed Forge 1.8.9 -> 1.12.2 migration failed"))
        } finally {
            if (bundledJar != null) {
                Forge189SdkIndex.forgetTemporary(bundledJar)
                val connection = URL("jar:" + bundledJar.toUri().toURL() + "!/").openConnection() as JarURLConnection
                connection.jarFile.close()
                Files.deleteIfExists(bundledJar)
            }
        }

        val resourceRoot = Forge189JavaLayout.resourceRoots(project).firstOrNull() ?: project.resolve("src/main/resources")
        val atFile = resourceRoot.resolve("META-INF/modporter_at.cfg")
        val atRel = project.relativize(atFile).toString().replace('\\', '/')
        val buildFile = project.resolve("build.gradle")
        val targetIndex = Forge189SdkIndex.of(targetSdk)
        val preExistingAtEntries = collectExistingAtEntries(resourceRoot, atFile, targetIndex)
        val allAtEntries = (result.atEntries + preExistingAtEntries).toSortedSet()

        val changes = result.edits.map {
            Change(project.relativize(it.file), it.line, "Migrate resolved 1.8.9 SDK reference to 1.12.2",
                it.before, it.after, Confidence.HIGH, it.rule)
        } + bundled.map {
            Change(project.relativize(it), 1, "Link target release of bundled API library", it.fileName.toString(), "",
                Confidence.HIGH, "forge189-1122-bundled-api")
        } + result.generated.keys.map {
            Change(project.relativize(it), 1, "Generate zero-reflection 1.12.2 compatibility helper", "", it.fileName.toString(),
                Confidence.HIGH, "forge189-1122-compat")
        } + if (allAtEntries.isNotEmpty()) {
            listOf(Change(project.relativize(atFile), 1, "Emit static Forge Access Transformer entries",
                "", allAtEntries.joinToString("; "), Confidence.HIGH, "forge189-1122-access-transformer"))
        } else emptyList()

        if (apply && result.errors.isEmpty()) {
            bundled.forEach { Files.deleteIfExists(it) }
            result.sources.forEach { (file, text) -> Files.writeString(file, text, StandardCharsets.UTF_8) }
            result.generated.forEach { (file, text) ->
                Files.createDirectories(file.parent)
                Files.writeString(file, text, StandardCharsets.UTF_8)
            }
            if (allAtEntries.isNotEmpty()) {
                Files.createDirectories(atFile.parent)
                val existing = if (Files.isRegularFile(atFile)) Files.readString(atFile).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet()
                val merged = (existing + allAtEntries).sorted()
                Files.writeString(atFile, merged.joinToString("\n") + "\n", StandardCharsets.UTF_8)
                wireAccessTransformerInBuild(buildFile, atRel)
            }
        }
        return PassResult(name, if (apply && result.errors.isNotEmpty()) emptyList() else changes, result.errors)
    }

    private fun collectExistingAtEntries(resourceRoot: Path, modporterAtFile: Path, targetIndex: Forge189SdkIndex): Set<String> {
        val entries = LinkedHashSet<String>()
        val dirs = listOf(resourceRoot, resourceRoot.resolve("META-INF")).filter { Files.isDirectory(it) }
        for (dir in dirs) {
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith("_at.cfg") && it != modporterAtFile }
                    .forEach { file ->
                        Files.readString(file).lineSequence()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("#") }
                            .forEach { entry ->
                                val parts = entry.split(Regex("\\s+"))
                                if (parts.size >= 2 && targetIndex.has(parts[1])) {
                                    entries += entry
                                }
                            }
                    }
            }
        }
        return entries
    }

    internal fun wireAccessTransformerInBuild(buildFile: Path, atRel: String) {
        if (!Files.isRegularFile(buildFile)) return
        var text = Files.readString(buildFile)
        val nl = if ("\r\n" in text) "\r\n" else "\n"
        var changed = false
        if ("accessTransformer" !in text) {
            val mc = Regex("""(?m)^minecraft\s*\{""").find(text)
            if (mc != null) {
                val pos = mc.range.last + 1
                text = text.substring(0, pos) + "${nl}    accessTransformer = file('$atRel')" + text.substring(pos)
                changed = true
            }
        }
        val resInclude = Regex("""(resources\s*\{[^}]*\binclude\s*\()""")
        val m = resInclude.find(text)
        if (m != null && "META-INF" !in text.substring(m.range.first, (m.range.last + 200).coerceAtMost(text.length))) {
            text = text.replaceRange(m.range, m.groupValues[1] + "'META-INF/**', ")
            changed = true
        }
        if ("FMLAT" !in text) {
            text += "${nl}jar { manifest { attributes 'FMLAT': 'modporter_at.cfg' } }${nl}"
            changed = true
        } else {
            val updatedFmlAt = text.replace(
                Regex("""(['"]FMLAT['"]\s*:\s*)(['"])[^'"]*\2"""),
                "${'$'}1${'$'}2modporter_at.cfg${'$'}2"
            )
            if (updatedFmlAt != text) {
                text = updatedFmlAt
                changed = true
            }
        }
        if (changed) Files.writeString(buildFile, text, StandardCharsets.UTF_8)
    }

    companion object {
        private val PACKAGE = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")

        private fun resource(path: String): String? =
            Forge189To1122TypedApiPass::class.java.getResourceAsStream(path)?.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }

        private val table by lazy {
            Forge189ApiRules.loadAll(
                requireNotNull(resource("/routes/forge189to1122/forge189-1122-class-moves.tsv")) { "Missing 1.8.9 -> 1.12.2 class moves" },
                requireNotNull(resource("/routes/forge189to1122/forge189-1122-auto-events.rules")) { "Missing auto event rules" },
                requireNotNull(resource("/routes/forge189to1122/forge189-1122-api.rules")) { "Missing 1.8.9 -> 1.12.2 API rules" }
            )
        }

        private val renames by lazy {
            Forge189MemberRenames.load(
                requireNotNull(resource("/routes/forge189to1122/forge189-1122-renames.tsv")) { "Missing renames table" },
                requireNotNull(resource("/routes/forge189to1122/forge189-1122-hidden-fields.tsv")) { "Missing hidden fields table" },
                requireNotNull(resource("/routes/forge189to1122/forge189-1122-hidden-methods.tsv")) { "Missing hidden methods table" }
            )
        }

        fun compat(name: String): String? = resource("/routes/forge189to1122/compat/$name.jtxt")

        private val compatIndex by lazy {
            requireNotNull(resource("/routes/forge189to1122/compat/index.txt")) { "Missing compat index" }
                .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
    }
}

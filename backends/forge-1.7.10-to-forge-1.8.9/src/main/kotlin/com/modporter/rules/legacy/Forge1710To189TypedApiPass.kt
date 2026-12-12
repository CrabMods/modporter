package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.io.File
import java.net.JarURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider

/**
 * Port every source SDK reference through the typed migration table. The source and target SDKs are the
 * deobfuscated Forge jars of both versions (`modporter.legacy.sourceSdk`, `modporter.legacy.targetSdk`);
 * `modporter.legacy.sourceClasspath` adds the source-version libraries the mod compiles against, and
 * `modporter.legacy.targetClasspath` the target releases of them: an API both lists carry is ported like the SDK.
 */
internal class Forge1710To189TypedApiPass(private val sdkPair: com.modporter.registry.SdkPair? = null) : Pass {
    override val name = "Legacy Forge typed API migration"
    override val order = 117

    private fun classpath(property: String): List<Path> = System.getProperty(property).orEmpty()
        .split(File.pathSeparatorChar).filter { it.isNotBlank() }.map { Path.of(it) }.filter { Files.isRegularFile(it) }

    /** Jars a ForgeGradle 1.x project compiles against from its own `libs` folder. */
    private fun bundledLibraries(project: Path): List<Path> {
        val folder = project.resolve("libs")
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.list(folder).use { entries ->
            entries.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar") }.sorted().toList()
        }
    }

    /**
     * ForgeGradle 1.x compiles `src/api/java` as the `api` source set and leaves it out of the mod jar: a copy of
     * another mod's API to link against. Where that mod has a target release among the target libraries (official,
     * or a dependency ported by this route), the copy is that library: it is compiled against the source SDK for its
     * exact source signatures, paired like a library jar, and left out of the port, which links the target release.
     */
    private fun bundledApi(project: Path, files: List<Path>, paired: Set<String>, renamed: (String) -> String): List<Path> {
        val root = project.resolve("src/api/java")
        return files.filter { file ->
            if (!file.startsWith(root)) return@filter false
            val pkg = PACKAGE.find(Files.readString(file))?.groupValues?.get(1) ?: return@filter false
            renamed("$pkg.${file.fileName.toString().removeSuffix(".java")}").substringBeforeLast('.', "") in paired
        }
    }

    // Some 1.x projects embed copies of a dependency's entire @API package in main.
    // A second definition can silently win class loading with an incompatible descriptor.
    // Only link a complete package from one required provider declaring the same API identity.
    private fun embeddedApi(project: Path, files: List<Path>, libraries: List<Path>): List<Path> {
        val main = project.resolve("src/main/java")
        val descriptors = files.filter { it.startsWith(main) && it.fileName.toString() == "package-info.java" }
        if (descriptors.isEmpty()) return emptyList()
        val required = mutableSetOf<String>()
        for (file in files) {
            val text = Files.readString(file)
            if ("required" !in text || "cpw.mods.fml.common.Mod" !in text) continue
            val unit = runCatching { com.github.javaparser.StaticJavaParser.parse(text) }.getOrNull() ?: continue
            for (annotation in unit.findAll(com.github.javaparser.ast.expr.NormalAnnotationExpr::class.java)) {
                if (annotation.nameAsString !in setOf("Mod", "cpw.mods.fml.common.Mod")) continue
                val arg = annotation.pairs.singleOrNull { it.nameAsString == "dependencies" }?.value ?: continue
                if (!arg.isStringLiteralExpr) continue
                arg.asStringLiteralExpr().asString().split(';').forEach {
                    if (it.substringBefore(':').trim() in setOf("required", "required-after", "required-before"))
                        required += it.substringAfter(':').substringBefore('@').trim()
                }
            }
        }
        if (required.isEmpty()) return emptyList()
        val providers = libraries.map { LegacySdkIndex.of(it) }.filter { sdk -> sdk.classes.values.any { it.modId in required } }
        return descriptors.flatMap { file ->
            val text = Files.readString(file)
            if ("cpw.mods.fml.common.API" !in text) return@flatMap emptyList()
            val unit = runCatching { com.github.javaparser.StaticJavaParser.parse(text) }.getOrNull() ?: return@flatMap emptyList()
            val pkg = unit.packageDeclaration.orElse(null) ?: return@flatMap emptyList()
            val api = pkg.annotations.singleOrNull { it.name.identifier == "API" && it.isNormalAnnotationExpr }
                ?.asNormalAnnotationExpr() ?: return@flatMap emptyList()
            fun literal(key: String) = api.pairs.singleOrNull { it.nameAsString == key }?.value
                ?.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString()
            val id = (literal("owner") ?: return@flatMap emptyList()) to
                (literal("provides") ?: return@flatMap emptyList())
            val name = pkg.nameAsString
            val members = files.filter { it.parent == file.parent }
            val match = providers.singleOrNull { sdk ->
                sdk.classes["$name.package-info"]?.api == id &&
                    members.all { sdk.has("$name." + it.fileName.toString().removeSuffix(".java")) }
            }
            if (match != null) members else emptyList()
        }
    }

    /** Compile [sources] (with the rest of their source root on the source path) against [classpath] into a jar. */
    private fun compileBundled(project: Path, sources: List<Path>, classpath: List<Path>): Path {
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: throw IllegalArgumentException("Pairing bundled API sources with their target release needs a JDK compiler")
        val output = Files.createTempDirectory("modporter-bundled-api")
        try {
            val diagnostics = DiagnosticCollector<JavaFileObject>()
            val ok = compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { manager ->
                val options = listOf("-proc:none", "-nowarn", "-g:none", "--release", "8", "-encoding", "UTF-8",
                    "-classpath", classpath.joinToString(File.pathSeparator),
                    "-sourcepath", listOf("src/api/java", "src/main/java").joinToString(File.pathSeparator) { project.resolve(it).toString() }, "-d", output.toString())
                compiler.getTask(null, manager, diagnostics, options, null,
                    manager.getJavaFileObjectsFromPaths(sources)).call()
            }
            if (!ok) {
                val first = diagnostics.diagnostics.firstOrNull { it.kind == javax.tools.Diagnostic.Kind.ERROR }
                throw IllegalArgumentException("Bundled API sources do not compile against the source SDK: " +
                    "${first?.source?.name?.let { project.relativize(Path.of(it)) }}:${first?.lineNumber}: ${first?.getMessage(null)}")
            }
            val jar = Files.createTempFile("modporter-bundled-api", ".jar")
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

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val sourceSdk = sdkPair?.source ?: System.getProperty("modporter.legacy.sourceSdk")?.let { Path.of(it) }
        val targetSdk = sdkPair?.target ?: System.getProperty("modporter.legacy.targetSdk")?.let { Path.of(it) }
        if (sourceSdk == null || targetSdk == null || !Files.isRegularFile(sourceSdk) || !Files.isRegularFile(targetSdk)) {
            return PassResult(name, emptyList(), listOf(
                "The typed legacy migration needs the deobfuscated source and target Forge SDK jars " +
                    "(modporter.legacy.sourceSdk and modporter.legacy.targetSdk)"))
        }
        val libraries = sdkPair?.sourceClasspath ?: classpath("modporter.legacy.sourceClasspath")
        val targetLibraries = sdkPair?.targetClasspath ?: classpath("modporter.legacy.targetClasspath")
        val renamed = { name: String ->
            table.packages.firstOrNull { name.startsWith(it.first) }?.let { it.second + name.removePrefix(it.first) } ?: name
        }
        val packetWrites = LegacyScalaPackets.plan(project,libraries,targetLibraries)
        val paired = LegacySdkIndex.packages(targetLibraries)
        val all = Forge1710To189JavaLayout.javaFiles(project, includeTests = true)
        val bundled = bundledApi(project, all, paired, renamed) + embeddedApi(project, all, targetLibraries)
        val bundledJar = try {
            if (bundled.isEmpty()) null
            else compileBundled(project, bundled, listOf(sourceSdk) + libraries + bundledLibraries(project))
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf(e.message ?: "Bundled API sources do not compile"))
        }
        val result = try {
            val files = all - bundled.toSet()
            val sourceLibraries = libraries + listOfNotNull(bundledJar)
            // A library API released for both versions is ported like the SDK; the mod's own copies stay mod code.
            val own = files.mapNotNullTo(HashSet()) { file ->
                val text = Files.readString(file)
                val pkg = PACKAGE.find(text)?.groupValues?.get(1)
                val simple = file.fileName.toString().removeSuffix(".java")
                if (pkg == null) simple else "$pkg.$simple"
            }
            val isOwn = { name: String -> name.substringBefore('$') in own }
            val engine = LegacyTypedEngine(project, files,
                LegacySdkIndex.combined(sourceSdk, sourceLibraries, paired, isOwn, renamed),
                LegacySdkIndex.combined(targetSdk, targetLibraries, paired, isOwn),
                listOf(sourceSdk) + sourceLibraries + bundledLibraries(project), table, renames, { compat(it) }, compatIndex)
            engine.run()
        } catch (e: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf(e.message ?: "Typed legacy migration failed"))
        } finally {
            if (bundledJar != null) {
                LegacySdkIndex.forgetTemporary(bundledJar)
                // Javassist opens jar: URLs through the JDK cache. Release only this invocation's
                // private archive on Windows, never change the process-wide URL caching policy.
                val connection = URL("jar:" + bundledJar.toUri().toURL() + "!/").openConnection() as JarURLConnection
                connection.jarFile.close()
                Files.deleteIfExists(bundledJar)
            }
        }
        val build = project.resolve("build.gradle")
        val plugin = result.generated.entries.singleOrNull { it.key.fileName.toString() == "LegacyVillagerPlugin.java" }
        val manifest = plugin?.let {
            if (!Files.isRegularFile(build) || "FMLCorePlugin" in Files.readString(build)) {
                return PassResult(name, emptyList(), listOf("Cannot safely install the villager bridge into this build"))
            }
            val pkg = requireNotNull(PACKAGE.find(it.value)).groupValues[1]
            "\njar { manifest { attributes 'FMLCorePlugin': '$pkg.LegacyVillagerPlugin', 'FMLCorePluginContainsFMLMod': 'true' } }\n"
        }
        val changes = result.edits.map {
            Change(project.relativize(it.file), it.line, "Port a resolved source SDK reference", it.before, it.after,
                Confidence.HIGH, it.rule)
        } + packetWrites.keys.map { file ->
            Change(project.relativize(file), 1, "Keep raw packet bytes without a length prefix",
                "writeByteArray", "writeArray", Confidence.HIGH, "forge1710-189-scala-packet-write")
        } + bundled.map {
            Change(project.relativize(it), 1, "Link the target release of a bundled library API instead of its copy",
                it.fileName.toString(), "", Confidence.HIGH, "forge1710-189-bundled-api")
        } + result.generated.keys.map {
            Change(project.relativize(it), 1, "Generate a legacy compatibility type", "", it.fileName.toString(),
                Confidence.HIGH, "forge1710-189-compat")
        } + listOfNotNull(manifest?.let {
            Change(project.relativize(build), 1, "Preserve registered numeric villager professions", "", it,
                Confidence.HIGH, "forge1710-189-villager-manifest")
        })
        if (apply && result.errors.isEmpty()) {
            if (manifest != null) Files.writeString(build, manifest, java.nio.file.StandardOpenOption.APPEND)
            packetWrites.forEach { (file, text) -> Files.writeString(file, text) }
            bundled.forEach { Files.delete(it) }
            result.sources.forEach { (file, text) -> Files.writeString(file, text) }
            result.generated.forEach { (file, text) ->
                Files.createDirectories(file.parent)
                Files.writeString(file, text)
            }
        }
        val forced = sdkPair == null && apply && System.getProperty("modporter.legacy.writeWithErrors") == "true" && result.errors.isNotEmpty()
        if (forced) {
            bundled.forEach { Files.deleteIfExists(it) }
            result.sources.forEach { (file, text) -> Files.writeString(file, text) }
            result.generated.forEach { (file, text) -> Files.createDirectories(file.parent); Files.writeString(file, text) }
        }
        return PassResult(name, if (apply && result.errors.isNotEmpty() && !forced) emptyList() else changes, result.errors)
    }

    companion object {
        private val PACKAGE = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")

        private fun resource(path: String): String? =
            Forge1710To189TypedApiPass::class.java.getResourceAsStream(path)?.use { String(it.readAllBytes(), Charsets.UTF_8) }

        private val table by lazy {
            LegacyApiRules.load(requireNotNull(resource("/routes/legacy/forge1710-189-api.rules")) { "Missing legacy API rules" })
        }
        private val renames by lazy {
            LegacyRenames.load(requireNotNull(resource("/routes/legacy/forge1710-189-renames.tsv")) { "Missing legacy renames" },
                requireNotNull(resource("/routes/legacy/forge189-hidden-fields.tsv")) { "Missing hidden field table" })
        }

        fun compat(name: String): String? = resource("/routes/legacy/compat/$name.jtxt")

        private val compatIndex by lazy {
            resource("/routes/legacy/compat/index.txt").orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
    }
}

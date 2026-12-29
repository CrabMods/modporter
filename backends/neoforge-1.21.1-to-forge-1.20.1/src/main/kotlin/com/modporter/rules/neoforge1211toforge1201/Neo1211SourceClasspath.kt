package com.modporter.rules.neoforge1211toforge1201

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ClassLoaderTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.routes.MigrationContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Resolves the source project's real NeoForge 1.21.1 compile classpath from Gradle
 * caches/project files so reverse rules can prove symbol ownership before rewriting.
 * Uses environment variables only (no hardcoded machine paths).
 */
internal class Neo1211SourceClasspath(
    private val context: MigrationContext
) : Pass {
    override val name = "neoforge@1.21.1 source classpath"
    override val order = -2
    override val migratesBuildRoot = true

    @Volatile var resolved: Boolean = false
        private set
    @Volatile var resolvedJars: List<Path> = emptyList()
        private set
    private var solver: CombinedTypeSolver? = null
    private var resolvedSummary: String = "unresolved"

    override fun analyze(projectDir: Path): PassResult = resolve(projectDir)
    override fun apply(projectDir: Path): PassResult = resolve(projectDir)

    fun parserConfiguration(): ParserConfiguration {
        val cfg = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        solver?.let { cfg.setSymbolResolver(JavaSymbolSolver(it)) }
        return cfg
    }

    private fun resolve(projectDir: Path): PassResult {
        val hasBuild = Files.isRegularFile(projectDir.resolve("build.gradle")) ||
            Files.isRegularFile(projectDir.resolve("build.gradle.kts"))
        if (!hasBuild) {
            resolved = false
            return PassResult(name, emptyList())
        }
        val combined = CombinedTypeSolver()
        combined.add(ReflectionTypeSolver())
        combined.add(ClassLoaderTypeSolver(ClassLoader.getPlatformClassLoader()))

        val sourceRoots = mutableListOf<Path>()
        val mainJava = projectDir.resolve("src/main/java")
        if (mainJava.isDirectory()) {
            combined.add(JavaParserTypeSolver(mainJava))
            sourceRoots.add(mainJava)
        }

        val jars = linkedSetOf<Path>()
        // 1. Check project build/moddev or nfrt artifacts when already built
        val moddevDir = projectDir.resolve("build/moddev/artifacts")
        if (moddevDir.isDirectory()) {
            Files.walk(moddevDir).use { stream ->
                stream.filter { it.isRegularFile() && it.toString().endsWith(".jar") && !it.toString().endsWith("-sources.jar") }
                    .forEach { jars.add(it) }
            }
        }
        // 2. Check GRADLE_USER_HOME companion libraries for bus/fancymodloader/mergetool/authlib
        val gradleHome = System.getenv("GRADLE_USER_HOME")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: Path.of(System.getProperty("user.home"), ".gradle")
        val modulesDir = gradleHome.resolve("caches/modules-2/files-2.1")
        if (modulesDir.isDirectory()) {
            listOf(
                "net.neoforged/bus/8.0.5",
                "net.neoforged/bus/8.0.2",
                "net.neoforged.fancymodloader/loader/4.0.45",
                "net.neoforged.fancymodloader/loader/4.0.42",
                "net.neoforged/mergetool/2.0.3",
                "com.mojang/authlib/6.0.54",
                "com.mojang/brigadier",
                "org.slf4j/slf4j-api"
            ).forEach { rel ->
                val d = modulesDir.resolve(rel)
                if (d.isDirectory()) {
                    Files.walk(d).use { s ->
                        s.filter { it.isRegularFile() && it.toString().endsWith(".jar") && !it.toString().endsWith("-sources.jar") && !it.toString().endsWith("-javadoc.jar") }
                            .sorted()
                            .limit(1)
                            .forEach { jars.add(it) }
                    }
                }
            }
        }
        // 3. Also check project-local ng_execute / moddev / modules NeoForge jars
        if (jars.none { "neoforge-21.1" in it.fileName.toString() && !it.fileName.toString().endsWith("-userdev.jar") && "-client-extra" !in it.fileName.toString() }) {
            val nfModDir = modulesDir.resolve("net.neoforged/neoforge")
            if (nfModDir.isDirectory()) {
                runCatching {
                    Files.walk(nfModDir, 4).use { s ->
                        s.filter {
                            val fn = it.fileName.toString()
                            it.isRegularFile() &&
                                fn.startsWith("neoforge-21.1") &&
                                fn.endsWith(".jar") &&
                                !fn.endsWith("-sources.jar") &&
                                !fn.endsWith("-javadoc.jar") &&
                                !fn.endsWith("-userdev.jar") &&
                                "-client-extra" !in fn
                        }.sorted(
                            Comparator.comparingInt<Path> { p ->
                                val fn = p.fileName.toString()
                                when {
                                    "-universal.jar" in fn -> 0
                                    "-merged.jar" in fn -> 1
                                    else -> 2
                                }
                            }.thenByDescending { it.fileName.toString() }
                        ).limit(1).forEach { jars.add(it) }
                    }
                }
            }
        }
        val ngDir = gradleHome.resolve("caches/neoformruntime")
        if (jars.none { "neoforge-21.1" in it.fileName.toString() && !it.fileName.toString().endsWith("-userdev.jar") && "-client-extra" !in it.fileName.toString() } && ngDir.isDirectory()) {
            runCatching {
                Files.walk(ngDir, 4).use { s ->
                    s.filter {
                        val fn = it.fileName.toString()
                        it.isRegularFile() &&
                            fn.startsWith("neoforge-21.1") &&
                            fn.endsWith(".jar") &&
                            !fn.endsWith("-sources.jar") &&
                            !fn.endsWith("-javadoc.jar") &&
                            !fn.endsWith("-userdev.jar") &&
                            "-client-extra" !in fn
                    }.sorted(
                        Comparator.comparingInt<Path> { p ->
                            val fn = p.fileName.toString()
                            when {
                                "-universal.jar" in fn -> 0
                                "-merged.jar" in fn -> 1
                                else -> 2
                            }
                        }.thenByDescending { it.fileName.toString() }
                    ).limit(1).forEach { jars.add(it) }
                }
            }
        }

        // Also support explicit MODPORTER_NEO1211_CLASSPATH override (path-separator list of jars)
        System.getenv("MODPORTER_NEO1211_CLASSPATH")?.takeIf { it.isNotBlank() }?.let { raw ->
            raw.split(File.pathSeparator).map { it.trim() }.filter { it.isNotEmpty() }.forEach { p ->
                val path = Path.of(p)
                if (path.isRegularFile()) jars.add(path)
            }
        }

        var loaded = 0
        for (jar in jars) {
            runCatching {
                combined.add(JarTypeSolver(jar))
                loaded++
            }
        }
        solver = combined
        resolvedJars = jars.toList()
        resolved = loaded > 0 && jars.any { "neoforge" in it.fileName.toString().lowercase() || "minecraft" in it.fileName.toString().lowercase() }
        resolvedSummary = "Loaded $loaded JARs and ${sourceRoots.size} source roots (resolved=$resolved)."
        return PassResult(
            name,
            emptyList(),
            notes = listOf(ReportNote("source-classpath", resolvedSummary))
        )
    }
}

package com.modporter.rules.neoforge262to2612

import com.github.javaparser.ast.expr.MethodCallExpr
import com.modporter.core.pipeline.ProjectCopy
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

internal data class ColorSite(val file: Path, val line: Int, val column: Int, val constant: String)

internal class Neo262ColorBindings(
    private val offline: Boolean = false,
    private val resolve: ((Path, Path, Path) -> Unit)? = null,
) {
    fun prove(project: Path): Set<ColorSite> {
        val wrapper = project.resolve("gradle/wrapper/gradle-wrapper.jar")
        if (!wrapper.isRegularFile() && resolve == null) return emptySet()
        val home = System.getenv("MODPORTER_JAVA_25_HOME")
            ?: if (Runtime.version().feature() == 25 || resolve != null) System.getProperty("java.home") else return emptySet()
        val java = Path.of(home, "bin", if (File.separatorChar == '\\') "java.exe" else "java")
        val temp = Files.createTempDirectory("mp-262-bindings-")
        try {
            val copy = temp.resolve("project")
            ProjectCopy.copy(project, copy)
            val input = temp.resolve("compile-inputs")
            (resolve ?: ::resolveClasspath)(copy, java, input)
            val helper = temp.resolve("ColorBindings.java")
            helper.writeBytes(checkNotNull(javaClass.getResourceAsStream("/rules/neoforge262to2612/ColorBindings.java")).use { it.readBytes() })
            val output = temp.resolve("verified")
            run(copy, listOf(java.toString(), helper.toString(), input.toString(), output.toString()))
            return output.readLines().map { line ->
                val (file, row, column, field) = line.split('\t')
                val source = Path.of(file).normalize()
                require(source.startsWith(copy))
                val original = project.resolve(copy.relativize(source))
                require(Files.mismatch(original, source) == -1L)
                ColorSite(original, row.toInt(), column.toInt(), field)
            }.toSet()
        } catch (_: IOException) {
            // An unavailable compiler, classpath or source is a failed proof. The caller
            // emits the specific CoreLib refusal instead of trusting lexical ownership.
            return emptySet()
        } finally {
            Files.walk(temp).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun resolveClasspath(copy: Path, java: Path, input: Path) {
        val init = input.resolveSibling("source.init.gradle")
        init.writeText("""
            allprojects { p ->
                plugins.withId('java') {
                    tasks.register('modporterColorInputs') {
                        def compile = p.tasks.named('compileJava', JavaCompile)
                        dependsOn(compile.get().classpath)
                        doLast {
                            def cp = compile.get().classpath.asPath
                            def src = compile.get().source.files.collect { it.absolutePath }.sort()
                            new File(System.getProperty('modporter.inputs')).setText(([cp] + src).join('\n'), 'UTF-8')
                        }
                    }
                }
            }
        """.trimIndent())
        run(copy, buildList {
            addAll(listOf(java.toString(), "-cp", "gradle/wrapper/gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
                "-I", init.toString(), "-Dmodporter.inputs=$input", "-Dorg.gradle.java.home=${java.parent.parent}",
                ":modporterColorInputs", "--no-daemon", "--no-configuration-cache", "--max-workers=3"))
            if (offline) add("--offline")
        })
    }

    private fun run(directory: Path, args: List<String>) {
        val builder = ProcessBuilder(args).directory(directory.toFile()).redirectErrorStream(true)
        builder.environment()["JAVA_HOME"] = Path.of(args.first()).parent.parent.toString()
        val proc = builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        if (!proc.waitFor(180, TimeUnit.SECONDS)) {
            proc.descendants().forEach { it.destroyForcibly() }
            proc.destroyForcibly()
            throw IOException("Source binding timed out")
        }
        if (proc.exitValue() != 0) throw IOException("Source binding failed")
    }
}

internal fun Set<ColorSite>.proves(file: Path, call: MethodCallExpr, field: String): Boolean {
    val pos = call.begin.orElse(null) ?: return false
    return ColorSite(file, pos.line, pos.column, field) in this
}

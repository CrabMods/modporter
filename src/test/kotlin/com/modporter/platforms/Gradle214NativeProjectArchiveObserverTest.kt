package com.modporter.platforms

import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Classpath
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ConsumerTask
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Module
import com.modporter.platforms.ObservedGradleModuleSelection.Scope
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import com.modporter.platforms.ObservedGradleModuleSelection.SourceSet
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Gradle214NativeProjectArchiveObserverTest {
    @TempDir
    lateinit var own: Path

    @Test fun `overlapping artifact and external classpath identity prevents process launch`() {
        val f = fixture()
        var launched = false
        val error = runCatching {
            f.run(Classpath(listOf(f.output), mapOf(f.output to "0".repeat(64)))) {
                launched = true
                error("The invalid observer should not have launched")
            }
        }.exceptionOrNull()
        check(!launched && error is IllegalArgumentException && error.message?.contains("overlapping") == true)
    }

    @Test fun `zero process exit without native callbacks cannot produce any linkage receipt`() {
        val f = fixture()
        var launched = false
        var runtime: Path? = null
        var processLog: Path? = null
        var observerLog: Path? = null
        val failure = runCatching {
            f.run(Classpath(listOf(f.output), emptyMap())) { prepared ->
                launched = true
                check(Files.isRegularFile(prepared.observerInit))
                check(Files.readString(prepared.observerInit).contains("ProjectComponentIdentifier"))
                check(prepared.tasks == listOf(":compileJava"))
                runtime = prepared.directory
                processLog = prepared.rawLog
                observerLog = prepared.observerLog
                ProcessBuilder(javaExecutable(),"-version")
            }
        }.exceptionOrNull()
        check(launched && failure is IllegalArgumentException &&
            failure.message == "Native Gradle task observations were incomplete")
        check(!Files.exists(requireNotNull(runtime)))
        check(Files.readString(requireNotNull(processLog)).contains("version"))
        check(Files.isRegularFile(requireNotNull(observerLog)))
    }

    @Test fun `preparation exception cleans only the owned run tree without following a link`() {
        val f = fixture()
        val outside = Files.createDirectory(own.resolve("outside"))
        val outsideProof = Files.writeString(outside.resolve("keep.txt"),"leave this")
        val sentinel = IllegalStateException("toolchain preparation failed")
        var runtime: Path? = null
        var raw: Path? = null
        val failure = runCatching {
            f.run(Classpath(listOf(f.output),emptyMap())) { prepared ->
                runtime = prepared.directory
                raw = prepared.rawLog
                Files.writeString(prepared.gradleHome.resolve("reproducible-cache"),"remove this")
                runCatching { Files.createSymbolicLink(prepared.gradleHome.resolve("not-owned"),outside) }
                throw sentinel
            }
        }.exceptionOrNull()
        check(failure === sentinel)
        check(!Files.exists(requireNotNull(runtime)))
        check(Files.isRegularFile(requireNotNull(raw)))
        check(Files.readString(outsideProof) == "leave this")
    }

    @Test fun `timeout stops actual child before cleaning and allows its raw log to survive`() {
        val f = fixture()
        var runtime: Path? = null
        var raw: Path? = null
        val aliveMarker=own.resolve("child-observed-active")
        val failure=runCatching {
            f.run(Classpath(listOf(f.output),emptyMap()), 5000L) { launch ->
                runtime=launch.directory
                raw=launch.rawLog
                val cp = listOf(ObserverSleepingJvm::class.java, Unit::class.java).map {
                    Path.of(it.protectionDomain.codeSource.location.toURI()).toString()
                }.distinct().joinToString(java.io.File.pathSeparator)
                ProcessBuilder(javaExecutable(),"-cp",cp,ObserverSleepingJvm::class.java.name,
                    launch.directory.toString(),aliveMarker.toString())
            }
        }.exceptionOrNull()
        check(failure is IllegalStateException && failure.message == "Native Gradle archive observation timed out")
        // Windows can signal process exit before releasing the child's inherited file handles.
        // Assert the original log survived, then require that it can actually be rotated.
        val log = requireNotNull(raw)
        check(Files.isRegularFile(log))
        val rotated = own.resolve("terminated-child.log")
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (true) {
            try {
                Files.move(log, rotated)
                break
            } catch (busy: java.nio.file.FileSystemException) {
                if (System.nanoTime() >= deadline) throw busy
                Thread.sleep(25)
            }
        }
        check(Files.readString(aliveMarker) == "runtime present in actual child")
        check(Files.readString(rotated).contains("managed child started"))
        check(!Files.exists(requireNotNull(runtime)))
    }

    private fun javaExecutable()=Path.of(System.getProperty("java.home"),"bin",
        if (System.getProperty("os.name").lowercase().contains("win")) "java.exe" else "java").toString()

    private fun fixture(): Fixture {
        val base = own.toRealPath()
        return Fixture(Files.createDirectory(base.resolve("project")), Files.createDirectory(base.resolve("scratch")))
    }

    private class Fixture(private val root: Path, private val scratch: Path) {
        private val support = Files.createDirectory(root.resolve("support"))
        private val edge = Archive(":support", ":support:jar", "support/build/libs/support.jar")
        val output: Path = root.resolve(edge.relativeOutput)
        private val platform = PlatformCoordinate("forge", "1.12.2")
        private val task = ConsumerTask(":", "main", ":compileJava")
        private val helper = Module(":support","support","support/build.gradle",emptyList(),listOf(edge))
        private val primary = Module(":","","build.gradle",
            listOf(SourceSet("main",listOf("src/main/java"),emptyList(),setOf(":support"),listOf(edge))),emptyList())

        fun run(
            classpath: Classpath, timeoutMillis: Long = 15000L,
            prepare: (Gradle214NativeProjectArchiveObserver.PreparedLaunch) -> ProcessBuilder,
        ) =
            Gradle214NativeProjectArchiveObserver.run(root,scratch,
                Selection(platform,":",listOf(Scope(helper,support,emptySet()),Scope(primary,root,setOf(":support")))),
                mapOf(edge to output),mapOf(task to classpath),{"a".repeat(64)},timeoutMillis,prepare)
    }
}

object ObserverSleepingJvm {
    @JvmStatic fun main(args: Array<String>) {
        check(Files.isDirectory(Path.of(args[0])))
        Files.writeString(Path.of(args[1]),"runtime present in actual child")
        println("managed child started")
        Thread.sleep(30_000)
    }
}

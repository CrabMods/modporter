package com.modporter.platforms

import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.io.PhysicalFileIdentity.DefaultSystemProbe
import com.modporter.core.io.PhysicalFileIdentity.SystemProbe
import com.modporter.core.io.PhysicalFileIdentity.WindowsHandleInfo
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.Consumer
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ConsumerTask
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ProjectComponent
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.Task
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.TaskOutcome
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Module
import com.modporter.platforms.ObservedGradleModuleSelection.Scope
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import com.modporter.platforms.ObservedGradleModuleSelection.SourceSet
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeGradleProjectArchiveAttestationTest {
    @TempDir
    lateinit var temp: Path

    private val route = PlatformCoordinate("forge", "1.12.2")
    private val edge = Archive(":support", ":support:jar", "support/build/libs/support.jar")
    private val compileJava = ConsumerTask(":", "main", ":compileJava")

    @Test fun `current successful producer and consumer tasks link the exact archive bytes`() {
        val f = fixture()
        val session = f.start()
        f.produce(session)
        session.beforeConsumer(session.identity(), f.consumer(session))
        session.afterConsumer(f.compile(session), "main")
        val link = session.completeNativeLaunch(session.identity(), 0).single()
        check(link.module == ":" && link.sourceSet == "main" && link.taskPath == ":compileJava")
        val archive = link.archives.single()
        check(archive.edge == edge && archive.byteCount == Files.size(f.seed) && archive.sha256 == sha(f.seed))
        reject { session.completeNativeLaunch(session.identity(), 0) }
    }

    @Test fun `preexisting outputs and nonexecuted producer tasks cannot prove a fresh archive`() {
        val stale = fixture()
        Files.copy(stale.seed, stale.output)
        reject { stale.start() }
        val unobserved = fixture()
        val s0 = unobserved.start()
        Files.copy(unobserved.seed, unobserved.output)
        reject { s0.produced(unobserved.producer(s0), edge, unobserved.output) }
        for (status in listOf(TaskOutcome.UP_TO_DATE, TaskOutcome.FROM_CACHE, TaskOutcome.SKIPPED, TaskOutcome.FAILED)) {
            val f = fixture()
            val session = f.start()
            f.beginProducer(session)
            Files.copy(f.seed, f.output)
            reject { session.produced(f.producer(session).copy(outcome = status), edge, f.output) }
        }
    }

    @Test fun `same bytes and basename are insufficient without exact project component and launch binding`() {
        val f = fixture()
        val session = f.start()
        f.produce(session)
        val duplicate = f.root.resolve("other/support.jar")
        Files.createDirectories(duplicate.parent)
        Files.copy(f.output, duplicate)
        reject { session.beforeConsumer(session.identity(), f.consumer(session, ProjectComponent(session.identity(), ":support", duplicate))) }
        reject { session.beforeConsumer(session.identity(), f.consumer(session, ProjectComponent(session.identity(), ":", f.output))) }
        val foreign = session.identity().copy(nonce = "0".repeat(32))
        reject { session.beforeConsumer(session.identity(), f.consumer(session, ProjectComponent(foreign, ":support", f.output))) }
        reject { session.beforeConsumer(session.identity().copy(root = temp), f.consumer(session)) }
        reject { session.beforeConsumer(session.identity().copy(platform = PlatformCoordinate("forge", "1.16.5")), f.consumer(session)) }
        reject { session.beforeConsumer(session.identity(), f.consumer(session).copy(task = compileJava.copy(taskPath = ":compileTestJava"))) }
    }

    @Test fun `actual output drift during consumer or before process success forfeits proof`() {
        fun verifyDrift(afterCompile: Boolean) {
            val f = fixture()
            val session = f.start()
            f.produce(session)
            session.beforeConsumer(session.identity(), f.consumer(session))
            if (afterCompile) session.afterConsumer(f.compile(session), "main")
            Files.writeString(f.output, "tampered bytes")
            reject {
                if (afterCompile) session.completeNativeLaunch(session.identity(), 0)
                else session.afterConsumer(f.compile(session), "main")
            }
        }
        verifyDrift(false)
        verifyDrift(true)
    }

    @Test fun `missing consumer failed process or drifting authenticated inputs yield no receipt`() {
        val f = fixture()
        val session = f.start()
        f.produce(session)
        reject { session.completeNativeLaunch(session.identity(), 0) }
        session.beforeConsumer(session.identity(), f.consumer(session))
        session.afterConsumer(f.compile(session), "main")
        reject { session.completeNativeLaunch(session.identity(), 1) }
        reject { session.completeNativeLaunch(session.identity(), 0) }
        val changed = fixture()
        val s = changed.start()
        changed.inputDigest = "b".repeat(64)
        reject { changed.beginProducer(s) }
    }

    @Test fun `null fileKey without provable Windows identity fails closed instead of matching null to null`() {
        val f = fixture()
        val nullArchiveProbe = object : SystemProbe {
            override fun isWindowsFileSystem(path: Path): Boolean = false
            override fun toRealPath(path: Path): Path = DefaultSystemProbe.toRealPath(path)
            override fun readBasicAttributes(path: Path): BasicFileAttributes {
                val real = DefaultSystemProbe.readBasicAttributes(path)
                return object : BasicFileAttributes by real {
                    override fun fileKey(): Any? = if (real.isDirectory) path else null
                }
            }
            override fun unixLinkCount(path: Path): Long = 1L
            override fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo =
                error("unexpected Windows probe")
        }
        val session = f.start(PhysicalFileIdentity(nullArchiveProbe))
        f.beginProducer(session)
        Files.copy(f.seed, f.output)
        val failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            session.produced(f.producer(session), edge, f.output)
        }
        org.junit.jupiter.api.Assertions.assertEquals(PhysicalFileIdentity.ERR_MISSING_IDENTITY, failure.message)
    }

    @Test fun `simulated Windows NTFS null fileKey succeeds for ordinary archive and rejects same-bytes identity swap`() {
        val f = fixture()
        var archiveFileId = 9001L
        val winProbe = object : SystemProbe {
            override fun isWindowsFileSystem(path: Path): Boolean = true
            override fun toRealPath(path: Path): Path = DefaultSystemProbe.toRealPath(path)
            override fun readBasicAttributes(path: Path): BasicFileAttributes {
                val real = DefaultSystemProbe.readBasicAttributes(path)
                return object : BasicFileAttributes by real {
                    override fun fileKey(): Any? = null
                }
            }
            override fun unixLinkCount(path: Path): Long? = null
            override fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo =
                WindowsHandleInfo(
                    isDirectory = expectedDirectory,
                    isReparsePoint = false,
                    linkCount = 1,
                    volumeSerial = 0x55AA1122L,
                    fileIdLow = if (expectedDirectory) 1L else archiveFileId,
                    fileIdHigh = 0L,
                )
        }
        val winIdentity = PhysicalFileIdentity(winProbe)

        // 1. Clean ordinary archive commit under simulated Windows NTFS (fileKey() == null) succeeds.
        val ok = f.start(winIdentity)
        f.produce(ok)
        ok.beforeConsumer(ok.identity(), f.consumer(ok))
        ok.afterConsumer(f.compile(ok), "main")
        val link = ok.completeNativeLaunch(ok.identity(), 0).single()
        check(link.archives.single().sha256 == sha(f.seed))

        // 2. Replacing the archive with identical bytes and timestamp but a new Windows FILE_ID_128 is rejected.
        val swapFixture = fixture()
        archiveFileId = 9002L
        val swapSession = swapFixture.start(winIdentity)
        swapFixture.produce(swapSession)
        val clone = swapFixture.root.resolve("same-bytes.jar")
        Files.copy(swapFixture.output, clone)
        val fixedTime = FileTime.from(Instant.ofEpochSecond(1_700_000_000L))
        Files.setLastModifiedTime(swapFixture.output, fixedTime)
        Files.setLastModifiedTime(clone, fixedTime)
        Files.move(clone, swapFixture.output, ATOMIC_MOVE, REPLACE_EXISTING)
        archiveFileId = 9003L
        reject { swapSession.beforeConsumer(swapSession.identity(), swapFixture.consumer(swapSession)) }
    }

    @Test fun `hard-linked and symlinked producer archives are refused`() {
        val hard = fixture()
        val hardSession = hard.start()
        hard.beginProducer(hardSession)
        Files.createLink(hard.output, hard.seed)
        reject { hardSession.produced(hard.producer(hardSession), edge, hard.output) }

        val sym = fixture()
        val symSession = sym.start()
        sym.beginProducer(symSession)
        Files.createSymbolicLink(sym.output, sym.seed)
        reject { symSession.produced(sym.producer(symSession), edge, sym.output) }
    }

    private fun fixture(): Fixture {
        val root = Files.createTempDirectory(temp.toRealPath(), "owned-").toRealPath()
        val seed = root.resolve("sample.jar")
        val path = PlatformCoordinate::class.java.name.replace('.', '/') + ".class"
        JarOutputStream(Files.newOutputStream(seed)).use { out ->
            out.putNextEntry(JarEntry(path))
            PlatformCoordinate::class.java.getResourceAsStream("/$path")!!.use { it.copyTo(out) }
            out.closeEntry()
        }
        return Fixture(root, seed)
    }

    private inner class Fixture(val root: Path, val seed: Path) {
        val output = root.resolve(edge.relativeOutput)
        var inputDigest = "a".repeat(64)
        init { Files.createDirectories(output.parent) }
        private val provider = Module(":support", "support", "support/build.gradle", emptyList(), listOf(edge))
        private val primary = Module(":", "", "build.gradle",
            listOf(SourceSet("main", listOf("src/main/java"), emptyList(), setOf(":support"), listOf(edge))),
            emptyList())
        fun start(fileIdentity: PhysicalFileIdentity = PhysicalFileIdentity.Default): NativeGradleProjectArchiveAttestation {
            val selected = Selection(route, ":", listOf(
                Scope(provider, root.resolve("support"), emptySet()), Scope(primary, root, setOf(":support"))))
            return NativeGradleProjectArchiveAttestation.open(root, route, selected, mapOf(edge to output), setOf(compileJava), fileIdentity) {
                inputDigest
            }
        }
        fun beginProducer(s: NativeGradleProjectArchiveAttestation) {
            s.beforeProducer(s.identity(), edge.producerModule, edge.taskPath, edge)
        }
        fun producer(s: NativeGradleProjectArchiveAttestation) =
            Task(s.identity(), edge.producerModule, edge.taskPath, TaskOutcome.EXECUTED_SUCCESS)
        fun produce(s: NativeGradleProjectArchiveAttestation) {
            beginProducer(s)
            Files.copy(seed, output)
            s.produced(producer(s), edge, output)
        }
        fun consumer(s: NativeGradleProjectArchiveAttestation,
                     component: ProjectComponent = ProjectComponent(s.identity(), edge.producerModule, output)) =
            Consumer(compileJava, listOf(component))
        fun compile(s: NativeGradleProjectArchiveAttestation) =
            Task(s.identity(), compileJava.module, compileJava.taskPath, TaskOutcome.EXECUTED_SUCCESS)
    }

    private fun sha(file: Path): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))

    private fun reject(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        } catch (_: IllegalStateException) {
            return
        }
        error("Unproved project artifact accepted")
    }
}

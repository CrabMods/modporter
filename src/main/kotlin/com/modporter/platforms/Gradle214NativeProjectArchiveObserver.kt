package com.modporter.platforms

import com.modporter.platforms.NativeGradleProjectArchiveAttestation.Consumer
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ConsumerTask
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.LinkReceipt
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ProjectComponent
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.Task
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.TaskOutcome
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import java.nio.charset.StandardCharsets.UTF_8
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit

/** Host-side callback driver for the built-in Gradle 2.14 native archive observer. */
internal object Gradle214NativeProjectArchiveObserver {
    data class Classpath(val orderedFiles: List<Path>, val approvedExternalSha256: Map<Path, String>)
    class PreparedLaunch internal constructor(
        val root: Path, val directory: Path, val observerInit: Path, val gradleHome: Path,
        val metadata: Map<String, String>, val tasks: List<String>,
        val rawLog: Path, val observerLog: Path,
    )
    private const val header = "modporter-native-gradle214-archive-v1"
    private const val observerResource = "/modporter/native-gradle/gradle214-project-archive-observer.gradle"

    /**
     * The trusted adapter prepares a builder for the authenticated project and native toolchain; this host
     * starts and owns the child process. The project Groovy and the init script run in the same Gradle
     * process: project code can see the event directory and nonce. This is a lifecycle/byte-consistency
     * proof for authorized trusted project code, not isolation against actively dishonest build scripts.
     * Do not expose user-provided project/receipt callbacks as external proof via a public CLI.
     * The toolchain adapter must not detach background workers from its managed process tree.
     */
    fun run(
        buildRoot: Path,
        ownedScratch: Path,
        selection: Selection,
        placements: Map<Archive, Path>,
        classpaths: Map<ConsumerTask, Classpath>,
        verifyInputs: () -> String,
        timeoutMillis: Long,
        prepareOnVerifiedToolchain: (PreparedLaunch) -> ProcessBuilder,
    ): List<LinkReceipt> {
        val root = buildRoot.toRealPath()
        val scratch = ownedScratch.toRealPath()
        require(root == buildRoot && scratch == ownedScratch && !scratch.startsWith(root) &&
                Files.isDirectory(scratch, NOFOLLOW_LINKS) && timeoutMillis in 1000L..900000L) {
            "Native Gradle observation requires separately owned scratch and a bounded timeout"
        }
        require(placements.keys.map { it.taskPath }.distinct().size == placements.size &&
                classpaths.keys.map { it.taskPath }.distinct().size == classpaths.size) {
            "Native observer requires individually identified Jar and JavaCompile tasks"
        }
        require(classpaths.values.all { approved ->
            approved.orderedFiles.distinct().size == approved.orderedFiles.size &&
                approved.approvedExternalSha256.keys.none { it in placements.values } &&
                approved.approvedExternalSha256.keys.all { it in approved.orderedFiles }
        }) { "Ambiguous or overlapping external and project classpath admission" }
        val runtime = Files.createTempDirectory(scratch, "modporter-gradle214-archive-").toRealPath()
        var activeProof: NativeGradleProjectArchiveAttestation? = null
        var activeProcess: Process? = null
        val descendants = linkedSetOf<ProcessHandle>()
        fun observeChildren(child: Process) {
            child.descendants().use { stream -> stream.forEach { descendants.add(it) } }
        }
        var failure: Throwable? = null
        try {
            val channel = Files.createDirectory(runtime.resolve("events"))
            val gradleHome = Files.createDirectory(runtime.resolve("gradle-home"))
            val manifest = runtime.resolve("trusted-task-plan.tsv")
            val init = runtime.resolve("gradle214-project-archive-observer.gradle")
            val protocolTable = listOf(listOf(header)) + placements.entries.sortedBy { it.key.taskPath }.map { (edge,p) ->
                listOf("producer",edge.producerModule,edge.taskPath,p.toString())
            } + classpaths.keys.sortedBy { it.taskPath }.map { c -> listOf("consumer",c.module,c.taskPath,c.sourceSet) }
            protocolTable.flatten().forEach(::validateToken)
            Files.writeString(manifest,protocolTable.joinToString("\n") { it.joinToString("\t") } + "\n",UTF_8)
            val resource = requireNotNull(javaClass.getResourceAsStream(observerResource))
            resource.use { Files.copy(it, init) }
            val manifestDigest = sha(manifest)
            val initDigest = sha(init)
            fun sealedInputs(): String {
                require(sha(manifest) == manifestDigest && sha(init) == initDigest) { "Native observer inputs changed" }
                return verifyInputs()
            }

            val proof = NativeGradleProjectArchiveAttestation.open(root, selection.source, selection, placements,
                classpaths.keys, ::sealedInputs)
            activeProof = proof
            val identity = proof.identity()
            val metadata = mapOf("MODPORTER_NATIVE214_NONCE" to identity.nonce,
                "MODPORTER_NATIVE214_EVENTS" to channel.toString(), "MODPORTER_NATIVE214_ROOT" to root.toString(),
                "MODPORTER_NATIVE214_PLAN" to manifest.toString())
            // Both retained logs are owned siblings of the disposable runtime.
            val rawLog = Files.createTempFile(scratch, runtime.fileName.toString(), ".raw.log")
            val observerLog = Files.createTempFile(scratch, runtime.fileName.toString(), ".observer.log")
            val command = PreparedLaunch(root,runtime,init,gradleHome,metadata,
                classpaths.keys.map { it.taskPath }.sorted(),rawLog,observerLog)
            val builder = prepareOnVerifiedToolchain(command)
            builder.environment().putAll(metadata)
            val process = builder.directory(root.toFile()).redirectErrorStream(true).redirectOutput(rawLog.toFile()).start()
            activeProcess = process
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            var sequence = 1
            val maximum = placements.size * 2 + classpaths.size * 2
            val admittedClasspath = mutableMapOf<ConsumerTask, List<Pair<String, Path>>>()
            while (process.isAlive) {
                observeChildren(process)
                check(System.nanoTime() < deadline) { "Native Gradle archive observation timed out" }
                val frame = channel.resolve("event-$sequence")
                if (!Files.exists(frame, NOFOLLOW_LINKS)) {
                    Thread.sleep(20)
                    continue
                }
                require(sequence <= maximum && frame.toRealPath() == frame &&
                    Files.isRegularFile(frame, NOFOLLOW_LINKS) && Files.size(frame) <= 262144) {
                    "Unexpected native observer frame"
                }
                val columns = Files.readString(frame,UTF_8).split('\t')
                require(columns.size >= 5 && columns[0] == identity.nonce)
                columns.forEach(::validateToken)
                val kind=columns[1]
                val project=columns[2]
                val task=columns[3]
                when(kind) {
                    "producer-before", "producer-after" -> {
                        val edge = placements.keys.singleOrNull { it.taskPath == task && it.producerModule == project }
                            ?: error("Unplanned Gradle Jar task")
                        val after = kind == "producer-after"
                        require(columns.size == if(after) 6 else 5)
                        val file = Path.of(columns[4])
                        require(file == placements.getValue(edge)) { "Unexpected Gradle Jar destination" }
                        if(!after) proof.beforeProducer(identity,project,task,edge)
                        else proof.produced(Task(identity,project,task,TaskOutcome.valueOf(columns[5])),edge,file)
                    }
                    "consumer-before", "consumer-after" -> {
                        require(columns.size >= 6)
                        val consumer = ConsumerTask(project,columns[4],task)
                        val expected = classpaths[consumer] ?: error("Unplanned Gradle JavaCompile task")
                        val after = kind == "consumer-after"
                        val entryStart=if(after) 7 else 6
                        require(columns.size >= entryStart)
                        val count=columns[entryStart-1].toInt()
                        require(count in 0..8192 && columns.size == entryStart + count*2)
                        val entries=(0 until count).map { index ->
                            columns[entryStart+index*2] to Path.of(columns[entryStart+index*2+1])
                        }
                        require(entries.map { it.second } == expected.orderedFiles) { "Actual JavaCompile classpath changed from the observed order" }
                        val external = entries.filter { it.first == "-" }.map { it.second }
                        require(external.size == external.toSet().size && external.toSet() == expected.approvedExternalSha256.keys) {
                            "Unrecognized file dependency on the actual compiler classpath"
                        }
                        external.forEach { file ->
                            require(sha(file) == expected.approvedExternalSha256.getValue(file)) {
                                "Approved compiler file bytes changed: $file"
                            }
                        }
                        if(!after) {
                            val components=entries.filter { it.first != "-" }.map { ProjectComponent(identity,it.first,it.second) }
                            proof.beforeConsumer(identity,Consumer(consumer,components))
                            require(admittedClasspath.put(consumer,entries) == null)
                        } else {
                            require(admittedClasspath.remove(consumer) == entries) {
                                "Gradle classpath component identities changed during the compiler action"
                            }
                            proof.afterConsumer(Task(identity,project,task,TaskOutcome.valueOf(columns[5])),consumer.sourceSet)
                        }
                    }
                    else -> error("Unsupported native Gradle observation kind")
                }
                // Retain accepted native frames, but never copy the freshness nonce into the audit log.
                Files.writeString(observerLog, columns.drop(1).joinToString("\t") + "\n", UTF_8, APPEND)
                val stagedAck=channel.resolve("ack-part-$sequence")
                val ack=channel.resolve("ack-$sequence")
                require(!Files.exists(stagedAck, NOFOLLOW_LINKS) && !Files.exists(ack, NOFOLLOW_LINKS))
                Files.writeString(stagedAck,identity.nonce,UTF_8,java.nio.file.StandardOpenOption.CREATE_NEW)
                Files.move(stagedAck,ack,ATOMIC_MOVE)
                sequence++
            }
            require(sequence == maximum + 1) { "Native Gradle task observations were incomplete" }
            return proof.completeNativeLaunch(identity,process.waitFor())
        } catch (t: Throwable) {
            failure = t
            activeProof?.abort()
            activeProcess?.let { child ->
                runCatching {
                    observeChildren(child)
                    descendants.toList().asReversed().filter { it.isAlive }.forEach { it.destroyForcibly() }
                    if (child.isAlive) {
                        child.destroyForcibly()
                        child.waitFor(2, TimeUnit.SECONDS)
                    }
                }.exceptionOrNull()?.let(t::addSuppressed)
            }
            throw t
        } finally {
            // Do not delete a live native launch tree, including observed single-use Gradle JVMs.
            if (activeProcess?.isAlive != true && descendants.none { it.isAlive }) {
                runCatching { removeOwnedRuntime(scratch, runtime) }.exceptionOrNull()?.let { problem ->
                    val upstream = failure
                    if (upstream == null) throw problem
                    upstream.addSuppressed(problem)
                }
            }
        }
    }

    private fun removeOwnedRuntime(scratch: Path, runtime: Path) {
        require(runtime.parent == scratch && runtime.fileName.toString().startsWith("modporter-gradle214-archive-") &&
            runtime == runtime.toRealPath() && !Files.isSymbolicLink(runtime)) {
            "Native archive observer cleanup escaped its leased scratch"
        }
        // Default FileVisitor semantics do not follow directory symlinks, even when deleting a symlink.
        Files.walkFileTree(runtime, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(file.startsWith(runtime))
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                require(dir.startsWith(runtime))
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun validateToken(value: String) {
        require(value.isNotEmpty() && value.none { it == '\t' || it == '\r' || it == '\n' || it == '\u0000' }) {
            "Unframed native Gradle observation token"
        }
    }
    private fun sha(file: Path): String {
        require(file.isAbsolute && Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file) {
            "Native observer requires a canonical regular input: $file"
        }
        val md = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file,NOFOLLOW_LINKS).use { stream ->
            val bytes=ByteArray(65536)
            while(true) {
                val n=stream.read(bytes)
                if(n<0) break
                if(n>0) md.update(bytes,0,n)
            }
        }
        return HexFormat.of().formatHex(md.digest())
    }
}

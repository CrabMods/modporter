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
import java.util.Collections
import java.util.concurrent.TimeUnit

/** Host-side callback driver for the built-in Gradle 2.14 native archive observer. */
internal object Gradle214NativeProjectArchiveObserver {
    data class Classpath(val orderedFiles: List<Path>, val approvedExternalSha256: Map<Path, String>)

    /** Internal host supplied independently compared v1 inventory for the exact selected source set. */
    data class Census(val javaSourceSha256: Map<Path,String>)
    data class CompilerPlan(val link: LinkReceipt, val sourceSha256: Map<Path,String>,
        val classpath: Classpath, val arguments: List<String>)
    /** No write/apply and no external caller or replayable receipt contains this callback. */
    data class CompilerPlans(
        val census: Map<ConsumerTask,Census>,
        val onObserved: (List<CompilerPlan>) -> Unit,
    )
    class PreparedLaunch internal constructor(
        val root: Path, val directory: Path, val observerInit: Path, val gradleHome: Path,
        val metadata: Map<String, String>, val tasks: List<String>,
        val rawLog: Path, val observerLog: Path,
    )
    /** In-process authority minted only after a trusted native launcher successfully observes both phases. */
    sealed interface VerifiedCompilerPlan {
        val root: Path
        val coordinate: PlatformCoordinate
        val inputs: CompilerPlan
        fun verifyCurrent()
    }
    /** Trusted launcher admits an exact module-local JavaCompile destination and one nominal output. */
    data class ClassOutputRequest(val destination: Path,val binaryName: String)
    private data class ClassOutputSeal(val file:Path,val binaryName:String,val sha256:String,val size:Int)
    private class CompilerRun(val archivePaths: Map<Archive,Path>,
        val classOutputs: Map<ConsumerTask,ClassOutputSeal>)
    private class CurrentCompilerPlan(
        val run: CompilerRun,
        override val root: Path,
        override val coordinate: PlatformCoordinate,
        override val inputs: CompilerPlan,
        private val recheck: () -> Unit,
    ) : VerifiedCompilerPlan {
        override fun verifyCurrent()=recheck()
    }
    /** Immutable authority for the actual unique nominal class bytes on the observed caller's project archive classpath. */
    sealed interface LinkedCompilerClass {
        val archive: Archive
        val artifactPath: Path
        val binaryName: String
        val classSha256: String
        fun readCurrent(): ByteArray
    }

    private class CurrentLinkedCompilerClass(
        override val archive: Archive,
        override val artifactPath: Path,
        override val binaryName: String,
        override val classSha256: String,
        val readChecked: () -> ObservedArchiveClassIdentity.Evidence,
    ) : LinkedCompilerClass {
        override fun readCurrent(): ByteArray {
            val evidence=readChecked()
            require(evidence.sha256()==classSha256) {"Linked compiler class changed since attribution"}
            return evidence.bytes()
        }
    }

    /**
     * Same-run compiler/archive attribution, not a claim that every archived member derived
     * from a particular source file. Use the actual class bytes for a subsequent body proof,
     * or prove that the selected producer compilation output equals this archive entry.
     */
    fun verifyLinkedCompilerClass(consumer: VerifiedCompilerPlan, producer: VerifiedCompilerPlan,
        archive: Archive, binaryName: String): LinkedCompilerClass {
        val caller=consumer as CurrentCompilerPlan
        val owner=producer as CurrentCompilerPlan
        require(caller.run===owner.run) {"Linked consumer and producer compiler plans are not from the same native run"}
        require(caller!==owner && caller.root==owner.root && caller.coordinate==owner.coordinate &&
            caller.inputs.link.module!=owner.inputs.link.module &&
            archive.producerModule==owner.inputs.link.module &&
            caller.inputs.link.sourceSet=="main" && owner.inputs.link.sourceSet=="main") {
            "Native compiler link does not select the proposed producer module"
        }
        val link=caller.inputs.link.archives.singleOrNull{it.edge==archive}
        require(link!=null) {"Native caller compiler did not consume the selected producer archive"}
        val path=caller.run.archivePaths.getValue(archive)
        require(caller.inputs.classpath.orderedFiles.count{it==path}==1 &&
            path !in caller.inputs.classpath.approvedExternalSha256) {
            "Native caller did not select the project archive component"
        }
        fun readChecked(): ObservedArchiveClassIdentity.Evidence {
            caller.verifyCurrent()
            owner.verifyCurrent()
            require(Files.size(path)==link.byteCount && sha(path)==link.sha256) {"Linked archive bytes changed"}
            val evidence=ObservedArchiveClassIdentity.inspect(caller.inputs.classpath.orderedFiles,path,binaryName)
            caller.verifyCurrent()
            owner.verifyCurrent()
            return evidence
        }
        val evidence=readChecked()
        return CurrentLinkedCompilerClass(archive,path,binaryName,evidence.sha256(),::readChecked)
    }
    /**
     * Confirms that the linked binary class equals the actual fresh JavaCompile output
     * witnessed before any subsequent Jar action. Scope is the whole admitted source
     * census; this does not establish which individual source file declared the class.
     */
    fun verifyCompiledLinkedClass(consumer: VerifiedCompilerPlan, producer: VerifiedCompilerPlan,
        archive: Archive, binaryName: String): LinkedCompilerClass {
        val linked=verifyLinkedCompilerClass(consumer,producer,archive,binaryName)
        val observed=producer as CurrentCompilerPlan
        val input=observed.inputs.link
        val captured=observed.run.classOutputs[ConsumerTask(input.module,input.sourceSet,input.taskPath)]
        require(captured!=null && captured.binaryName==binaryName) {
            "Selected producer JavaCompile did not witness the requested nominal output"
        }
        fun readChecked(): ObservedArchiveClassIdentity.Evidence {
            observed.verifyCurrent()
            val entry=linked.readCurrent()
            val emitted=currentCompileOutput(captured)
            require(entry.contentEquals(emitted.bytes())) {
                "Linked archive nominal class differs from the witnessed JavaCompile output"
            }
            observed.verifyCurrent()
            return emitted
        }
        val initial=readChecked()
        return CurrentLinkedCompilerClass(archive,linked.artifactPath,binaryName,initial.sha256(),::readChecked)
    }

    private fun currentCompileOutput(seal:ClassOutputSeal):ObservedArchiveClassIdentity.Evidence {
        val current=ObservedArchiveClassIdentity.inspectCompilerOutput(seal.file,seal.binaryName)
        require(current.sha256()==seal.sha256 && current.bytes().size==seal.size) {
            "Witnessed JavaCompile class output changed"
        }
        return current
    }

    private fun validateFutureDirectory(path:Path,scope:Path) {
        require(path.isAbsolute && path.normalize()==path && path.startsWith(scope) && path!=scope)
        val parent=generateSequence(path) { it.parent }.firstOrNull { Files.exists(it,NOFOLLOW_LINKS) }
        require(parent!=null && parent.startsWith(scope) && Files.isDirectory(parent,NOFOLLOW_LINKS) &&
            parent.toRealPath()==parent) {"Native JavaCompile destination is aliased or outside its project"}
    }

    private const val header = "modporter-native-gradle214-archive-v1"
    private const val observerResource = "/modporter/native-gradle/gradle214-project-archive-observer.gradle"
    private const val observer681Resource = "/modporter/native-gradle/gradle681-project-archive-observer.gradle"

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
    ): List<LinkReceipt> = runInternal(buildRoot,ownedScratch,selection,placements,classpaths,verifyInputs,
        timeoutMillis,null,null,null,emptyMap(),prepareOnVerifiedToolchain)

    fun runReadOnlyCompilerPlans(
        buildRoot: Path, ownedScratch: Path, selection: Selection, placements: Map<Archive,Path>,
        classpaths: Map<ConsumerTask,Classpath>, verifyInputs: () -> String, timeoutMillis: Long,
        plans: CompilerPlans, prepareOnVerifiedToolchain: (PreparedLaunch)->ProcessBuilder,
    ): List<LinkReceipt> = runInternal(buildRoot,ownedScratch,selection,placements,classpaths,verifyInputs,
        timeoutMillis,plans,null,null,emptyMap(),prepareOnVerifiedToolchain)

    /** The authorized launcher must pin the target Gradle distribution and JDK image independently. */
    fun runReadOnlyCompilerPlans681(
        buildRoot: Path, ownedScratch: Path, selection: Selection, placements: Map<Archive,Path>,
        classpaths: Map<ConsumerTask,Classpath>, verifyInputs: () -> String, timeoutMillis: Long,
        plans: CompilerPlans, approvedJdkHome: Path, prepareOnVerifiedToolchain: (PreparedLaunch)->ProcessBuilder,
    ): List<LinkReceipt> {
        require(selection.source==PlatformCoordinate("forge","1.16.5") &&
                approvedJdkHome.isAbsolute && approvedJdkHome.toRealPath()==approvedJdkHome &&
                Files.isDirectory(approvedJdkHome,NOFOLLOW_LINKS))
        return runInternal(buildRoot,ownedScratch,selection,placements,classpaths,verifyInputs,
            timeoutMillis,plans,approvedJdkHome,null,emptyMap(),prepareOnVerifiedToolchain)
    }

    /**
     * Route-internal only, never a parser for an on-disk receipt. The caller must share the same
     * authorization as the verified toolchain launch and the external ABI allowlist.
     */
    fun observeVerifiedCompilerPlans(
        buildRoot: Path, ownedScratch: Path, selection: Selection, placements: Map<Archive,Path>,
        classpaths: Map<ConsumerTask,Classpath>, verifyInputs: () -> String, timeoutMillis: Long,
        census: Map<ConsumerTask,Census>, target681Jdk: Path?,
        prepareOnVerifiedToolchain: (PreparedLaunch)->ProcessBuilder,
    ): List<VerifiedCompilerPlan> = observeVerifiedCompilerPlansWithOutputs(buildRoot,ownedScratch,selection,
        placements,classpaths,verifyInputs,timeoutMillis,census,target681Jdk,emptyMap(),prepareOnVerifiedToolchain)

    fun observeVerifiedCompilerPlansWithOutputs(
        buildRoot: Path, ownedScratch: Path, selection: Selection, placements: Map<Archive,Path>,
        classpaths: Map<ConsumerTask,Classpath>, verifyInputs: () -> String, timeoutMillis: Long,
        census: Map<ConsumerTask,Census>, target681Jdk: Path?,
        classOutputs: Map<ConsumerTask,ClassOutputRequest>,
        prepareOnVerifiedToolchain: (PreparedLaunch)->ProcessBuilder,
    ): List<VerifiedCompilerPlan> {
        if (target681Jdk==null) require(selection.source==PlatformCoordinate("forge","1.12.2"))
        else require(selection.source==PlatformCoordinate("forge","1.16.5") &&
                target681Jdk.isAbsolute && target681Jdk.toRealPath()==target681Jdk &&
                Files.isDirectory(target681Jdk,NOFOLLOW_LINKS))
        var output: List<VerifiedCompilerPlan>?=null
        runInternal(buildRoot,ownedScratch,selection,placements,classpaths,verifyInputs,timeoutMillis,
            CompilerPlans(census) {},target681Jdk,{ plans ->
                check(output==null)
                output=plans
            },classOutputs,prepareOnVerifiedToolchain)
        return requireNotNull(output)
    }

    private fun runInternal(
        buildRoot: Path, ownedScratch: Path, selection: Selection, placements: Map<Archive,Path>,
        classpaths: Map<ConsumerTask,Classpath>, verifyInputs: () -> String, timeoutMillis: Long,
        plans: CompilerPlans?, gradle681Jdk: Path?, onVerified: ((List<VerifiedCompilerPlan>)->Unit)?,
        classOutputs: Map<ConsumerTask,ClassOutputRequest>,
        prepareOnVerifiedToolchain: (PreparedLaunch)->ProcessBuilder,
    ): List<LinkReceipt> {
        require(plans==null || plans.census.keys==classpaths.keys) {"Missing native JavaCompile census"}
        val root = buildRoot.toRealPath()
        val requested=classOutputs.toMap()
        require(requested.isEmpty() || onVerified!=null && classpaths.keys.containsAll(requested.keys) &&
            requested.size<=64 && requested.values.map{it.destination}.distinct().size==requested.size) {
            "Output witnesses require unique current compiler plans and destinations"
        }
        val outputPaths=requested.mapValues { (task,request) ->
            val scope=selection.dependencyFirst.single{it.module.path==task.module}.directory
            validateFutureDirectory(request.destination,scope)
            val output=request.destination.resolve(ObservedArchiveClassIdentity.relativeClassFile(request.binaryName))
            validateFutureDirectory(output.parent,scope)
            require(!Files.exists(output,NOFOLLOW_LINKS)) {"Requested compiler output is not fresh"}
            output
        }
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
            val init = runtime.resolve(if(gradle681Jdk==null) "gradle214-project-archive-observer.gradle" else
                "gradle681-project-archive-observer.gradle")
            val versionHeader=if(gradle681Jdk==null) header else "modporter-native-gradle681-archive-v1"
            val protocolTable = listOf(listOf(versionHeader)) + placements.entries.sortedBy { it.key.taskPath }.map { (edge,p) ->
                listOf("producer",edge.producerModule,edge.taskPath,p.toString())
            } + classpaths.keys.sortedBy { it.taskPath }.map { c -> listOf("consumer",c.module,c.taskPath,c.sourceSet) }
            protocolTable.flatten().forEach(::validateToken)
            Files.writeString(manifest,protocolTable.joinToString("\n") { it.joinToString("\t") } + "\n",UTF_8)
            val resource = requireNotNull(javaClass.getResourceAsStream(if(gradle681Jdk==null) observerResource else observer681Resource))
            resource.use { Files.copy(it, init) }
            val manifestDigest = sha(manifest)
            val initDigest = sha(init)
            fun sealedInputs(): String {
                require(sha(manifest) == manifestDigest && sha(init) == initDigest) { "Native observer inputs changed" }
                return verifyInputs()
            }

            val readyInputs=sealedInputs()
            val proof = NativeGradleProjectArchiveAttestation.open(root, selection.source, selection, placements,
                classpaths.keys, ::sealedInputs)
            activeProof = proof
            val identity = proof.identity()
            val prefix=if(gradle681Jdk==null) "MODPORTER_NATIVE214_" else "MODPORTER_NATIVE_OBSERVER_"
            val metadata = linkedMapOf(prefix+"NONCE" to identity.nonce,
                prefix+"EVENTS" to channel.toString(), prefix+"ROOT" to root.toString(),
                prefix+"PLAN" to manifest.toString(),
                prefix+"COMPILER_FACTS" to (if(plans==null) "no" else "yes"),
                prefix+"COMPILER_OUTPUTS" to (if(requested.isEmpty()) "no" else "yes"))
            if(gradle681Jdk!=null) metadata[prefix+"JDK"]=gradle681Jdk.toString()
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
            val sourcesBefore = mutableMapOf<ConsumerTask,Pair<List<Path>,List<String>>>()
            val sourcesAfter = mutableMapOf<ConsumerTask,Pair<List<Path>,List<String>>>()
            val outputsBefore=mutableMapOf<ConsumerTask,Path>()
            val outputsAfter=mutableMapOf<ConsumerTask,ClassOutputSeal>()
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
                        requested.keys.filter { it.module==project }.forEach { selected ->
                            val captured=outputsAfter[selected]
                            require(captured!=null) {"Native Jar action preceded the witnessed JavaCompile output"}
                            currentCompileOutput(captured)
                        }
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
                        val cpEnd=entryStart+count*2
                        require(count in 0..8192 && columns.size >= cpEnd)
                        if (plans==null) require(columns.size==cpEnd)
                        else {
                            val tail=columns.drop(cpEnd)
                            val observed=validatedCompilerFacts(root,
                                if(requested.isEmpty())tail else tail.dropLast(2),
                                plans.census.getValue(consumer).javaSourceSha256)
                            if(requested.isNotEmpty()) {
                                require(tail.size>=2 && tail[tail.lastIndex-1]=="compiler-destination") {
                                    "Native compiler did not report the witnessed destination"
                                }
                                val claimed=requested[consumer]
                                if(claimed!=null) {
                                    val destination=Path.of(tail.last())
                                    require(destination==claimed.destination) {"Actual JavaCompile destination differs from the admitted path"}
                                    val scope=selection.dependencyFirst.single{it.module.path==consumer.module}.directory
                                    val output=outputPaths.getValue(consumer)
                                    validateFutureDirectory(destination,scope)
                                    validateFutureDirectory(output.parent,scope)
                                    if(!after) {
                                        require(outputsBefore.put(consumer,output)==null &&
                                            !Files.exists(output,NOFOLLOW_LINKS)) {"Native compiler output was not fresh before JavaCompile"}
                                    } else {
                                        require(TaskOutcome.valueOf(columns[5])==TaskOutcome.EXECUTED_SUCCESS &&
                                            outputsBefore.remove(consumer)==output) {"No fresh JavaCompile action for class output witness"}
                                        val emitted=ObservedArchiveClassIdentity.inspectCompilerOutput(output,claimed.binaryName)
                                        require(outputsAfter.put(consumer,ClassOutputSeal(output,claimed.binaryName,
                                            emitted.sha256(),emitted.bytes().size))==null)
                                    }
                                }
                            }
                            if(!after) require(sourcesBefore.put(consumer,observed)==null)
                            else {
                                require(sourcesBefore.remove(consumer)==observed)
                                require(sourcesAfter.put(consumer,observed)==null)
                            }
                        }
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
            val links=proof.completeNativeLaunch(identity,process.waitFor())
            if(plans!=null) {
                require(sourcesAfter.keys==plans.census.keys && sourcesBefore.isEmpty())
                require(outputsBefore.isEmpty() && outputsAfter.keys==requested.keys)
                outputsAfter.values.forEach { currentCompileOutput(it) }
                require(sealedInputs()==readyInputs)
                val snapshots=links.map { link ->
                    val key=ConsumerTask(link.module,link.sourceSet,link.taskPath)
                    val sources=plans.census.getValue(key).javaSourceSha256
                    require(sources.all { (path,digest)->sha(path)==digest })
                    val cp=classpaths.getValue(key)
                    require(cp.approvedExternalSha256.all { (path,digest)->sha(path)==digest })
                    require(link.archives.all { archive ->
                        val file=placements.getValue(archive.edge)
                        Files.size(file)==archive.byteCount && sha(file)==archive.sha256
                    }) {"Previously attested project artifact changed before the read-only plan"}
                    CompilerPlan(link,sources.toMap(),Classpath(cp.orderedFiles.toList(),cp.approvedExternalSha256.toMap()),
                        sourcesAfter.getValue(key).second)
                }
                plans.onObserved(snapshots)
                if(onVerified!=null) {
                    val run=CompilerRun(Collections.unmodifiableMap(placements.toMap()),
                        Collections.unmodifiableMap(outputsAfter.toMap()))
                    val verified=snapshots.map { snap ->
                        val frozen=snap.copy(
                            link=snap.link.copy(archives=Collections.unmodifiableList(snap.link.archives.toList())),
                            sourceSha256=Collections.unmodifiableMap(snap.sourceSha256.toMap()),
                            classpath=Classpath(Collections.unmodifiableList(snap.classpath.orderedFiles.toList()),
                                Collections.unmodifiableMap(snap.classpath.approvedExternalSha256.toMap())),
                            arguments=Collections.unmodifiableList(snap.arguments.toList()),
                        )
                        CurrentCompilerPlan(run,root,selection.source,frozen) {
                            require(verifyInputs()==readyInputs) {"Observed compiler launch inputs changed"}
                            run.classOutputs[ConsumerTask(frozen.link.module,frozen.link.sourceSet,frozen.link.taskPath)]
                                ?.let { currentCompileOutput(it) }
                            require(frozen.sourceSha256.all { (path,digest)->sha(path)==digest })
                            require(frozen.classpath.approvedExternalSha256.all { (path,digest)->sha(path)==digest })
                            require(frozen.link.archives.all { archive ->
                                val file=placements.getValue(archive.edge)
                                Files.isRegularFile(file,NOFOLLOW_LINKS) && Files.size(file)==archive.byteCount &&
                                    sha(file)==archive.sha256
                            }) {"Current project artifact no longer matches its observed compile"}
                        }
                    }
                    verified.forEach {it.verifyCurrent()}
                    onVerified(verified)
                }
            }
            return links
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

    internal fun validatedCompilerFacts(root: Path, columns: List<String>,
        census: Map<Path,String>): Pair<List<Path>,List<String>> {
        require(columns.size>=6 && columns[0]=="compiler-facts") {"Missing native compiler source facts"}
        val size=columns[1].toInt()
        require(size in 1..8192 && columns.size==2+size+4) {"Incomplete native compiler source facts"}
        val sources=columns.subList(2,2+size).map(Path::of)
        val options=columns.drop(2+size)
        require(options==listOf("1.8","1.8","UTF-8","-proc:none")) {
            "Unproved native compiler source/target/options"
        }
        require(sources==census.keys.sorted() && sources.all {
            it.startsWith(root) && it.fileName.toString().endsWith(".java") &&
                sha(it)==census.getValue(it)
        }) {"Native compiler inputs differ from the independently verified physical source census"}
        return sources to options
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

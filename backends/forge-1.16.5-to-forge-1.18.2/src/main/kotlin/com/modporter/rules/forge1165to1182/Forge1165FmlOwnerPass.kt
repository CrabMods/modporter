package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.routes.MigrationContext
import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.util.JavacTask
import com.sun.source.util.Trees
import com.sun.source.util.TreePathScanner
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.TypeElement
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/**
 * A closed Java source cohort and two distinct, pinned FML class paths. Each owner rule must
 * establish its own role on both sides before the existing namespace transaction may publish.
 */
internal abstract class Forge1165FmlOwnerPass(
    private val marker: Path,
    private val profileId: String,
    private val pairedInputs: Int,
    final override val name: String,
    private val refusal: String,
    private val description: String,
) : OutcomeGatePass {
    final override val order = 99
    private val packaged = profileId == Forge1165ConfigPackage.profile
    final override val registeredRuleIds =
        if (packaged) setOf(profileId, Forge1165ConfigPackage.rule) else setOf(profileId)
    final override val migratesBuildRoot = true
    final override fun analyze(projectDir: Path) = run(projectDir, false)
    final override fun apply(projectDir: Path) = if (packaged) {
        PassResult(name, emptyList(), errors = listOf("Package publication requires the joint outcome gate"))
    } else run(projectDir, true)

    final override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        gated(projectDir, precedingResults, false)
    final override fun apply(projectDir: Path, precedingResults: List<PassResult>) =
        gated(projectDir, precedingResults, true)

    private fun gated(projectDir: Path, prior: List<PassResult>, write: Boolean): PassResult {
        val blocked = prior.any { it.errorCount != 0 || it.skipped.isNotEmpty() }
        val resource = languages?.pending
        val checked = run(projectDir, write && !blocked && resource == null && !packaged)
        if (blocked) return if (checked.changes.isNotEmpty()) PassResult(name, emptyList(),
            errors = listOf("Earlier route obligations preclude FML publication")) else checked
        if (resource == null) return if (packaged && checked.changes.isNotEmpty()) {
            PassResult(name, emptyList(), errors = listOf("Missing bound package preimage"))
        } else checked
        val binding = bound
        val output = checked.changes.associate { it.file to it.after }
        val result = resource.finish(projectDir, checked, write) { installed ->
            if (binding == null) {
                require(prepare(projectDir) == null) { "FML inputs changed after an empty inventory" }
            } else {
                val expected = if (!installed) binding.input else binding.input.map { snapshot ->
                    output[snapshot.file]?.let { snapshot.copy(text = it) } ?: snapshot
                }
                binding.verifyInventory(expected)
            }
        }
        return if (packaged && result.errorCount == 0 && result.skipped.isEmpty() &&
            result.changes.any { it.ruleId == Forge1165ConfigPackage.rule }) {
            result.copy(acceptedMatches = result.acceptedMatches + Forge1165ConfigPackage.rule)
        } else result
    }

    protected data class Snapshot(val file: Path, val text: String) {
        fun asInput() = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors: Boolean) = text
        }
    }

    protected data class Edit(val start: Int, val end: Int, val replacement: String)
    protected data class Hit(val match: RuleExecution.Match, val role: String?, val edits: List<Edit>)
    protected data class Row(val hits: List<Hit>, val imports: List<Edit>, val blocked: Boolean)
    private enum class Exposure(val message: String) {
        LOOKUP("Dynamic class lookup may observe a moved FML binary name"),
        THREAD_GROUP("Thread-group inspection may expose the moved native group even through Object.toString"),
        EVENT_INTERFACES("Runtime interface inspection may observe a moved FML event marker"),
    }
    private data class Result(
        val rows: Map<Path, Row>, val valid: Boolean, val excludesMinecraft: Boolean, val exposure: Exposure?,
        val packageRoles: List<String>,
    ) {
        val complete get() = valid && excludesMinecraft && exposure == null && rows.values.any { it.hits.isNotEmpty() } &&
            rows.values.none { row -> row.blocked || row.hits.any { it.role == null } }
    }
    protected open val extraTargetInputs: Int get() = 0
    protected open val optionalLibraryPairs: Int get() = 0
    protected abstract fun openInputs(source: List<Path>, target: List<Path>): () -> Unit
    protected abstract fun binder(
        task: JavacTask, trees: Trees, old: Boolean, execution: RuleExecution, ruleId: String,
    ): (Snapshot, CompilationUnitTree) -> Row

    /** Share one javac universe and one transaction, never a pipeline of partly rewritten units. */
    protected fun combine(
        rules: List<Forge1165FmlOwnerPass>, task: JavacTask, trees: Trees, old: Boolean,
        execution: RuleExecution, ruleId: String,
    ): (Snapshot, CompilationUnitTree) -> Row {
        val readers = rules.map { it.profileId to it.binder(task, trees, old, execution, ruleId) }
        return { input, unit ->
            val rows = readers.map { (id, read) ->
                val row = read(input, unit)
                row.copy(hits = row.hits.map { hit ->
                    hit.copy(role = hit.role?.let { role -> "$id:$role" })
                })
            }
            Row(rows.flatMap { it.hits }, rows.flatMap { it.imports }, rows.any { it.blocked })
        }
    }

    // A callback can observe a moved owner without ever naming that owner. Resolve JDK
    // symbols across the cohort, including method references, without running any caller.
    private fun exposure(task: JavacTask, trees: Trees, units: List<CompilationUnitTree>): Exposure? {
        val loader = requireNotNull(task.elements.getTypeElement("java.lang.ClassLoader"))
        val movesGroups = profileId == Forge1165EffectiveSidePass.logicalThreadProfile
        val movesListeners = profileId == Forge1165ConfigListenerPass.profile ||
            profileId == Forge1165ConfigListenerPass.contextProfile ||
            profileId == Forge1165ConfigListenerPass.declarationsProfile || packaged
        val movesMarkers = profileId == Forge1165ModBusEventPass.profile || profileId == Forge1165FmlLifecyclePass.profile
        var found: Exposure? = null
        val scanner = object : TreePathScanner<Unit, Unit>() {
            private fun checkObserver() {
                if (found != null) return
                val member = trees.getElement(currentPath) as? ExecutableElement ?: return
                val type = member.enclosingElement as? TypeElement ?: return
                val owner = type.qualifiedName.toString()
                val name = member.simpleName.toString()
                found = when {
                    owner == "java.lang.Class" && name == "forName" -> Exposure.LOOKUP
                    owner == "java.lang.invoke.MethodHandles.Lookup" && name == "findClass" -> Exposure.LOOKUP
                    owner == "java.lang.invoke.MethodType" && name == "fromMethodDescriptorString" -> Exposure.LOOKUP
                    name in loaderMethods && task.types.isSubtype(task.types.erasure(type.asType()), loader.asType()) ->
                        Exposure.LOOKUP
                    (profileId == Forge1165ConfigListenerPass.declarationsProfile || packaged) &&
                        (owner == "java.lang.StackWalker" || owner == "java.lang.StackTraceElement" ||
                            (owner == "java.lang.Thread" && name in setOf("dumpStack", "getAllStackTraces", "getStackTrace")) ||
                            (owner == "java.lang.SecurityManager" && name == "getClassContext") ||
                            (owner == "java.lang.Throwable" && name in setOf("printStackTrace", "getStackTrace", "fillInStackTrace"))) ->
                        Exposure.LOOKUP
                    movesListeners && (owner == "java.lang.Class" ||
                        owner == "java.lang.invoke.MethodHandles.Lookup" || owner.startsWith("java.lang.reflect.") ||
                        (owner == "java.lang.Object" && name == "getClass")) -> Exposure.LOOKUP
                    movesGroups && name == "getThreadGroup" &&
                        (owner == "java.lang.Thread" || owner == "java.lang.SecurityManager") -> Exposure.THREAD_GROUP
                    movesGroups && owner == "java.lang.ThreadGroup" && name in groupObservers -> Exposure.THREAD_GROUP
                    movesMarkers && owner == "java.lang.Class" && name in interfaceObservers -> Exposure.EVENT_INTERFACES
                    else -> null
                }
            }
            override fun visitMethodInvocation(node: MethodInvocationTree, arg: Unit) {
                checkObserver()
                if (found == null) super.visitMethodInvocation(node, arg)
            }
            override fun visitMemberReference(node: MemberReferenceTree, arg: Unit) {
                checkObserver()
                if (found == null) super.visitMemberReference(node, arg)
            }
        }
        for (unit in units) {
            scanner.scan(unit, Unit)
            if (found != null) break
        }
        return found
    }

    private fun inspect(
        inputs: List<Snapshot>, classpath: List<Path>, old: Boolean, execution: RuleExecution,
        packageOwner: String? = null,
    ): Result {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A JDK with javac is required for $name" }
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath)
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val index = inputs.associateBy { it.file.toUri() }
            val options = listOf("-proc:none", "-implicit:none", "--release", if (old) "8" else "17")
            val task = compiler.getTask(null, fm, diagnostics, options, null, inputs.map { it.asInput() }) as JavacTask
            val units = task.parse().toList()
            task.analyze()
            require(units.size == inputs.size && units.map { it.sourceFile.toUri() }.toSet() == index.keys)
            val trees = Trees.instance(task)
            val inspectUnit = binder(task, trees, old, execution, profileId)
            val rows = units.associate { unit ->
                val input = index.getValue(unit.sourceFile.toUri())
                input.file to inspectUnit(input, unit)
            }
            // Neither the JDK nor any of the exact supported FML/EventBus inputs carries
            // net.minecraft classes. No generated source, inferred source path, or processor
            // is visible. Authored declarations in that namespace invalidate the exclusion.
            val excludesMinecraft = units.none {
                val pkg = it.packageName?.toString().orEmpty()
                pkg == "net.minecraft" || pkg.startsWith("net.minecraft.")
            } && minecraftOwners.none { task.elements.getTypeElement(it) != null }
            val observed = exposure(task, trees, units)
            val valid = diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }
            val roles = if (packageOwner != null && valid) {
                Forge1165ConfigPackageBindings(task, trees, old).verify(
                    units, rows.mapKeys { it.key.toUri() }.mapValues { entry -> entry.value.hits.map { it.role } }, packageOwner,
                )
            } else emptyList()
            return Result(rows, valid, excludesMinecraft, observed, roles)
        }
    }

    // Only one conventional production tree is modeled. Never silently drop sibling Java or
    // Kotlin producers, which might supply a same-named FML class outside src/main/java.
    private fun cohort(root: Path): List<Snapshot> {
        require(root.toRealPath() == root)
        val java = root.resolve("src/main/java")
        val ignored = setOf(".git", ".gradle", "build", "out", "run", "run-client", "run-server", "runs")
        val result = mutableListOf<Snapshot>()
        var bytes = 0L
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if ((dir.parent == root && dir.fileName.toString() in ignored) ||
                    dir == root.resolve("src/test") || dir == root.resolve(".modporter/tmp"))
                    return FileVisitResult.SKIP_SUBTREE
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!attrs.isSymbolicLink) { "Redirected FML input: $file" }
                val fileName = file.fileName.toString()
                val source = fileName.substringAfterLast('.', "")
                require(source !in setOf("kt", "groovy", "scala", "class") && fileName != "module-info.java" &&
                    (source != "java" || file.startsWith(java))) { "Unmodeled FML producer: $file" }
                if (source != "java") return FileVisitResult.CONTINUE
                require(Files.isRegularFile(file, NOFOLLOW_LINKS))
                bytes += attrs.size()
                require(bytes <= 12_582_912L && result.size < 4096) { "FML owner inventory limit exceeded" }
                result.add(Snapshot(file, Forge1165TranslatableConstructorPass.readNativeInput(file, 2_097_152)))
                return FileVisitResult.CONTINUE
            }
        })
        return result.sortedBy { it.file }
    }

    private data class Bound(
        val root: Path, val input: List<Snapshot>, val target: List<Path>,
        val original: Result, val execution: RuleExecution, val verifyInventory: (List<Snapshot>) -> Unit,
    ) {
        fun verify() = verifyInventory(input)
    }
    private var languages: Forge1165FmlLanguageStage? = null
    private var bound: Bound? = null
    private var provedAbsent = false

    /**
     * A missing named SDK is not a reason to hide any Minecraft obligation. Only the
     * explicit FML profiles can show that an entire normally attributed cohort contains no
     * reachable owner for the named passes. Keep each original pass and its report identity.
     */
    internal fun withMinecraftPasses(
        minecraft: List<Pass>, resources: Pass, allowExclusion: Boolean,
    ): List<Pass> {
        val languageStage = Forge1165FmlLanguageStage(resources)
        languages = languageStage
        val proof = object : ProjectScopedPass {
            override val name = "Forge closed FML owner inventory"
            override val order = 0
            override val migratesBuildRoot = true
            override fun analyze(projectDir: Path) = establish(projectDir)
            override fun apply(projectDir: Path) = establish(projectDir)
            private fun establish(project: Path): PassResult {
                bound = null
                provedAbsent = false
                try {
                    val evidence = prepare(project)
                    bound = evidence
                    if (evidence != null) {
                        provedAbsent = allowExclusion && (evidence.original.complete ||
                            (evidence.original.rows.values.all { it.hits.isEmpty() } &&
                                inspect(evidence.input, evidence.target, false, RuleExecution()).complete))
                        evidence.verify()
                    }
                } catch (_: Exception) {
                    // The ordinary owner pass returns the concrete diagnostic. No exclusion on failure.
                    bound = null
                    provedAbsent = false
                }
                val note = if (provedAbsent)
                    "Closed FML attribution excludes the Minecraft owners; named passes are not applicable."
                else "No closed FML exclusion. All normal Minecraft input requirements remain active."
                return PassResult(name, emptyList(), notes = listOf(ReportNote("Owner inventory", note)))
            }
            override fun finishProject(projectDir: Path) {
                bound = null
                provedAbsent = false
                languageStage.finishProject(projectDir)
            }
        }
        val guarded = minecraft.map { delegate ->
            object : Pass by delegate {
                private fun excluded(project: Path) = provedAbsent && bound?.root == project.toAbsolutePath().normalize()
                override fun isApplicable(projectDir: Path) =
                    delegate.isApplicable(projectDir) && !excluded(projectDir)
                override fun isApplicable(projectDir: Path, context: MigrationContext) =
                    delegate.isApplicable(projectDir, context) && !excluded(projectDir)
            }
        }
        return listOf(languageStage, proof) + guarded + this
    }

    private fun prepare(project: Path): Bound? {
        val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker, 16_384)
        val lines = markerText.removeSuffix("\n").split('\n')
        val fixed = 1 + 2 * pairedInputs + extraTargetInputs
        require(lines.first() == profileId && (lines.size == fixed || lines.size == fixed + 2 * optionalLibraryPairs)) {
            "Expected the complete ordered producer paths for $profileId"
        }
        val pairs = lines.drop(1).take(2 * pairedInputs).map { Path.of(it) }
        val targetOnly = lines.drop(1 + 2 * pairedInputs).take(extraTargetInputs).map { Path.of(it) }
        val libraries = lines.drop(fixed).map { Path.of(it) }
        val source = (pairs + libraries).filterIndexed { i, _ -> i % 2 == 0 }
        val target = pairs.filterIndexed { i, _ -> i % 2 == 1 } + targetOnly +
            libraries.filterIndexed { i, _ -> i % 2 == 1 }
        val verifyComponents = openInputs(source, target)
        val root = project.toAbsolutePath().normalize()
        val input = cohort(root)
        val bundle = if (packaged) Forge1165ConfigPackage.read(root) else null
        require(bundle == null || input.isNotEmpty()) { "Missing package Java owner" }
        if (input.isEmpty()) return null
        val execution = RuleExecution()
        val original = inspect(input, source, true, execution, bundle?.takeIf { it.original }?.owner)
        if (bundle != null) {
            val checked = if (bundle.original) original else {
                require(original.rows.values.all { it.hits.isEmpty() }) { "Mixed source and target package roles" }
                inspect(input, target, false, RuleExecution(), bundle.owner)
            }
            require(checked.complete && checked.packageRoles.isNotEmpty()) { "Unbound configuration package" }
        }
        return Bound(root, input, target, original, execution) { expected ->
            verifyComponents()
            bundle?.verify(expected != input)
            require(Forge1165TranslatableConstructorPass.readNativeInput(marker, 16_384) == markerText &&
                cohort(root) == expected) { "$name input drift after attribution" }
        }
    }

    private fun run(project: Path, write: Boolean): PassResult = try {
        val binding = bound ?: prepare(project)
        if (binding == null) PassResult(name, emptyList()) else {
            require(binding.root == project.toAbsolutePath().normalize())
            binding.verify()
            val (_, input, target, original, execution) = binding
            val hits = original.rows.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.match.refuse(reason) }
                return execution.recordIn(PassResult(name, emptyList(), skipped = listOf(reason)))
            }
            if (hits.isEmpty()) PassResult(name, emptyList())
            else if (original.exposure != null) held(original.exposure.message)
            else if (!original.complete) held(refusal)
            else {
                val output = input.map { snapshot ->
                    val row = original.rows.getValue(snapshot.file)
                    if (row.hits.isEmpty()) snapshot else {
                        val edits = (row.imports + row.hits.flatMap { it.edits }).distinct().sortedByDescending { it.start }
                        require(edits.zipWithNext().all { (x, y) -> y.end <= x.start }) { "Overlapping $name edits" }
                        snapshot.copy(text = edits.fold(snapshot.text) { text, e -> text.replaceRange(e.start, e.end, e.replacement) })
                    }
                }
                val emitted = inspect(output, target, false, RuleExecution(), original.packageRoles.firstOrNull())
                if (!emitted.complete || original.packageRoles != emitted.packageRoles || original.rows.any { (file, row) ->
                        row.hits.map { it.role } != emitted.rows.getValue(file).hits.map { it.role }
                    }) held("$name did not rebind to exactly the same native roles")
                else {
                    val plans = input.zip(output).filter { (a, b) -> a.text != b.text }
                        .map { (a, b) -> Forge1165NamespaceWriteback.Plan(a.file, a.text, b.text) }
                    binding.verify()
                    val io = if (write) Forge1165NamespaceWriteback().publish(plans, binding::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(), emptyList())
                    original.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    execution.recordIn(PassResult(name, plans.filter { it.path in io.written }.map {
                        Change(it.path, 1, description, it.before, it.after, Confidence.HIGH, profileId)
                    }, errors = io.errors))
                }
            }
        }
    } catch (failure: Exception) {
        PassResult(name, emptyList(), errors = listOf(failure.message ?: "$name attribution failed"))
    }

    private companion object {
        val groupObservers = setOf("getParent", "enumerate", "list")
        val interfaceObservers = setOf("getInterfaces", "getGenericInterfaces", "getAnnotatedInterfaces")
        val loaderMethods = setOf("loadClass", "findClass", "findLoadedClass", "findSystemClass")
        val minecraftOwners = setOf(
            Forge1165NativeStaticMathContracts.sourceOwner, Forge1165NativeStaticMathContracts.targetOwner,
            "net.minecraft.entity.Entity", "net.minecraft.entity.LivingEntity", "net.minecraft.entity.player.PlayerEntity",
            "net.minecraft.world.World", "net.minecraft.world.IBlockDisplayReader", "net.minecraft.world.LightType",
            "net.minecraft.world.DimensionType", "net.minecraft.util.math.BlockPos", "net.minecraft.util.DamageSource",
            "net.minecraft.world.entity.Entity", "net.minecraft.world.entity.LivingEntity", "net.minecraft.world.entity.player.Player",
            "net.minecraft.world.level.Level", "net.minecraft.world.level.BlockAndTintGetter", "net.minecraft.world.level.LightLayer",
            "net.minecraft.world.level.dimension.DimensionType", "net.minecraft.core.BlockPos", "net.minecraft.world.damagesource.DamageSource",
        )
    }
}

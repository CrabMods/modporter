package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Closed textual observation of a fresh native translatable component, never API/class migration. */
internal class Forge1165TranslatableConstructorPass(
    private val marker: Path,
    private val resourceId: Boolean = false,
) : Pass {
    override val name = if (resourceId) "Forge typed native resource identifier observation" else "Forge typed native translatable constructor"
    private val oldOwner = if (resourceId) oldResourceType else oldType
    private val targetOwner = if (resourceId) targetResourceType else targetType
    private val selectedProfile = if (resourceId) resourceProfile else profile
    override val order = 99
    override val registeredRuleIds = setOf(selectedProfile)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Source(val file: Path, val text: String) {
        fun input() = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors: Boolean) = text
        }
    }
    private data class Edit(val from: Int, val to: Int, val replacement: String)
    private data class Found(val edit: Edit?, val argCount: Int, val observer: String?, val match: RuleExecution.Match)
    private data class Checked(val constructors: List<Found>, val imports: List<Edit>, val packageShadow: Boolean)
    private data class Identity(val key: Any, val size: Long, val modified: java.nio.file.attribute.FileTime)

    private fun cohort(project: Path): List<Source> {
        require(project.toRealPath() == project)
        val src = project.resolve("src")
        val root = src.resolve("main/java")
        if (!Files.exists(src, NOFOLLOW_LINKS)) return emptyList()
        require(src.toRealPath() == src)
        var total = 0L
        return Files.walk(src).use { paths ->
            paths.sorted().filter { !it.startsWith(src.resolve("test")) }.map { p ->
                require(!Files.isSymbolicLink(p)) { "Redirected production source: $p" }
                if (!Files.isRegularFile(p, NOFOLLOW_LINKS)) return@map null
                val n = p.fileName.toString()
                require(n != "module-info.java" && !n.endsWith(".kt") && (!n.endsWith(".java") || p.startsWith(root))) {
                    "Unmodeled production source: $p"
                }
                if (!n.endsWith(".java")) return@map null
                total += identity(p).size
                require(total <= 12_582_912) { "Translation source cohort exceeds inventory limit" }
                Source(p, readNativeInput(p, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }

    private fun typeName(t: javax.lang.model.type.TypeMirror?): String? =
        ((t as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()

    private fun nativeCtor(e: ExecutableElement?, trees: Trees, owner: String, count: Int): Boolean {
        if (e == null || e.kind != ElementKind.CONSTRUCTOR || Modifier.PUBLIC !in e.modifiers) return false
        val type = e.enclosingElement as? TypeElement ?: return false
        if (!type.qualifiedName.contentEquals(owner) || trees.getPath(type) != null || trees.getPath(e) != null) return false
        val p = e.parameters.map { it.asType() }
        if (resourceId) return count in 1..2 && !e.isVarArgs && p.size == count && p.all { typeName(it) == "java.lang.String" }
        return when {
            count == 1 -> !e.isVarArgs && p.size == 1 && typeName(p[0]) == "java.lang.String"
            count >= 2 -> e.isVarArgs && p.size == 2 && typeName(p[0]) == "java.lang.String" &&
                typeName((p[1] as? ArrayType)?.componentType) == "java.lang.Object"
            else -> false
        }
    }

    private fun nonnullString(path: TreePath, trees: Trees): Boolean {
        if (typeName(trees.getTypeMirror(path)) != "java.lang.String") return false
        return when (val x = path.leaf) {
            is LiteralTree -> x.value is String
            is BinaryTree -> x.kind == Tree.Kind.PLUS
            is ParenthesizedTree -> nonnullString(TreePath(path, x.expression), trees)
            is IdentifierTree -> (trees.getElement(path) as? VariableElement)?.constantValue is String
            else -> false
        }
    }

    private fun constantString(path: TreePath, trees: Trees): String? =
        when (val expression = path.leaf) {
            is LiteralTree -> expression.value as? String
            is IdentifierTree, is MemberSelectTree -> (trees.getElement(path) as? VariableElement)?.constantValue as? String
            is ParenthesizedTree -> constantString(TreePath(path, expression.expression), trees)
            else -> null
        }

    private data class PathAlphabet(val nonempty: Boolean)
    private fun safeResourcePath(p: TreePath, trees: Trees, allowDecimal: Boolean): PathAlphabet? {
        constantString(p, trees)?.let { return if (validResourcePath.matches(it)) PathAlphabet(it.isNotEmpty()) else null }
        val ty = trees.getTypeMirror(p)
        if (allowDecimal && ty?.kind in decimalPrimitiveTypes) return PathAlphabet(true)
        if (typeName(ty) != "java.lang.String") return null
        return when (val x = p.leaf) {
            is ParenthesizedTree -> safeResourcePath(TreePath(p, x.expression), trees, allowDecimal)
            is BinaryTree -> if (x.kind != Tree.Kind.PLUS) null else {
                val a = safeResourcePath(TreePath(p, x.leftOperand), trees, true) ?: return null
                val b = safeResourcePath(TreePath(p, x.rightOperand), trees, true) ?: return null
                PathAlphabet(a.nonempty || b.nonempty)
            }
            else -> null
        }
    }

    private fun safeResourceArguments(path: TreePath, cls: NewClassTree, trees: Trees): Boolean {
        val parts = cls.arguments.map { TreePath(path, it) }
        return when (parts.size) {
            1 -> constantString(parts.single(), trees)?.let { validCompleteResource.matches(it) } ?: false
            2 -> constantString(parts[0], trees)?.let { validResourceNamespace.matches(it) } == true &&
                safeResourcePath(parts[1], trees, false)?.nonempty == true
            else -> false
        }
    }

    private fun observer(at: TreePath, trees: Trees, old: Boolean): String? {
        var p = at
        while (p.parentPath?.leaf is ParenthesizedTree) p = p.parentPath
        val s = p.parentPath ?: return null
        val t = s.leaf as? MemberSelectTree ?: return null
        if (t.expression !== p.leaf) return null
        val parent = s.parentPath ?: return null
        val invoke = parent.leaf as? MethodInvocationTree ?: return null
        if (invoke.methodSelect !== t || invoke.arguments.isNotEmpty() || invoke.typeArguments.isNotEmpty()) return null
        val m = trees.getElement(parent) as? ExecutableElement ?: return null
        val owner = m.enclosingElement as? TypeElement ?: return null
        val method = t.identifier.toString()
        val expected = if (resourceId) {
            if (method !in setOf("toString", "getNamespace", "getPath")) return null
            if (old) oldOwner else targetOwner
        } else when (method) {
            "getKey" -> if (old) oldType else targetType
            "getString" -> if (old) "net.minecraft.util.text.ITextComponent" else "net.minecraft.network.chat.Component"
            else -> return null
        }
        return method.takeIf { owner.qualifiedName.contentEquals(expected) &&
            trees.getPath(owner) == null && trees.getPath(m) == null &&
            Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers &&
            m.parameters.isEmpty() && typeName(m.returnType) == "java.lang.String" }
    }

    private fun check(sources: List<Source>, jar: Path, brigadier: Path, old: Boolean, execution: RuleExecution): Pair<Map<Path, Checked>, Boolean> {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Translation attribution needs a full JDK" }
        val d = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(d, null, Charsets.UTF_8).use { mgr ->
            mgr.setLocationFromPaths(StandardLocation.CLASS_PATH, listOf(jar, brigadier))
            // Java 8 source binding on the old route, Java 17 on the target.
            val task = compiler.getTask(null, mgr, d, listOf("-proc:none", "--release", if (old) "8" else "17"),
                null, sources.map { it.input() }) as JavacTask
            val units = task.parse().toList()
            task.analyze()
            val trees = Trees.instance(task)
            val byUri = sources.associateBy { it.file.toUri() }
            require(units.map { it.sourceFile.toUri() }.toSet() == byUri.keys)
            val output = linkedMapOf<Path, Checked>()
            for (u in units) {
                val f = byUri.getValue(u.sourceFile.toUri())
                val found = mutableListOf<Found>()
                val imports = mutableListOf<Edit>()
                var blocked = u.packageName?.toString()?.let { it == "net.minecraft" || it.startsWith("net.minecraft.") } ?: false
                val fq = if (old) oldOwner else targetOwner
                val simple = fq.substringAfterLast('.')
                val pos = trees.sourcePositions
                fun span(t: Tree): IntRange? {
                    val a = pos.getStartPosition(u, t)
                    val b = pos.getEndPosition(u, t)
                    return if (a < 0 || b <= a || b > f.text.length) null else a.toInt() until b.toInt()
                }
                if (old) for (i in u.imports.filter { !it.isStatic && it.qualifiedIdentifier.toString() == oldOwner }) {
                    val range = span(i)
                    if (range == null || !f.text.substring(range).matches(Regex("import[ \\t]+" + Regex.escape(oldOwner) + "[ \\t]*;"))) blocked = true
                    else imports.add(Edit(range.first, range.last + 1, ""))
                }
                object : TreePathScanner<Unit, Unit>() {
                    override fun visitClass(t: ClassTree, x: Unit) {
                        if (t.simpleName.contentEquals("net")) blocked = true
                        super.visitClass(t, x)
                    }
                    override fun visitTypeParameter(t: TypeParameterTree, x: Unit) {
                        if (t.name.contentEquals("net")) blocked = true
                        super.visitTypeParameter(t, x)
                    }
                    override fun visitVariable(t: VariableTree, x: Unit) {
                        if (t.name.contentEquals("net")) blocked = true
                        super.visitVariable(t, x)
                    }
                    override fun visitNewClass(t: NewClassTree, x: Unit) {
                        val identifier = t.identifier.toString()
                        val e = trees.getElement(currentPath) as? ExecutableElement
                        val own = (e?.enclosingElement as? TypeElement)?.qualifiedName?.toString()
                        if (own == fq || (old && (identifier == fq || identifier == simple) &&
                                (e == null || imports.isNotEmpty()))) {
                            val reader = observer(currentPath, trees, old)
                            val r = span(t.identifier)
                            val valid = r != null && f.text.substring(r) in setOf(simple, fq) &&
                                t.classBody == null && t.enclosingExpression == null && t.typeArguments.isEmpty() &&
                                nativeCtor(e, trees, fq, t.arguments.size) && reader != null &&
                                (if (resourceId) safeResourceArguments(currentPath, t, trees) else
                                    t.arguments.all { nonnullString(TreePath(currentPath, it), trees) })
                            val line = u.lineMap.getLineNumber(pos.getStartPosition(u, t).coerceAtLeast(0)).toInt()
                            found.add(Found(r?.takeIf { valid }?.let { Edit(it.first, it.last + 1, targetOwner) },
                                t.arguments.size, reader, execution.match(selectedProfile, f.file, line)))
                        }
                        super.visitNewClass(t, x)
                    }
                }.scan(u, Unit)
                output[f.file] = Checked(found, imports, blocked)
            }
            return output to d.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }
        }
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
        val selection = readNativeInput(marker, 16_384)
        val lines = selection.removeSuffix("\n").split('\n')
        require(lines.size == 5 && lines[0] == selectedProfile) { "Expected translation profile with two independently pinned SDKs and two stock Brigadier libraries" }
        val old = Path.of(lines[1])
        val target = Path.of(lines[2])
        val oldBrigadier = Path.of(lines[3])
        val targetBrigadier = Path.of(lines[4])
        val identities = listOf(marker, old, target, oldBrigadier, targetBrigadier).associateWith(::identity)
        fun verifyAuthority() {
            require(readNativeInput(marker, 16_384) == selection && identities.all { (p, s) -> identity(p) == s }) {
                "Translation SDK or profile selection drifted"
            }
            if (resourceId) nativeJar(old, oldSha, restoredMcpSha) else nativeJar(old, oldSha)
            nativeJar(target, targetSha)
            nativeJar(oldBrigadier, oldBrigadierSha)
            nativeJar(targetBrigadier, targetBrigadierSha)
        }
        verifyAuthority()
        val project = projectDir.toAbsolutePath().normalize()
        val before = cohort(project)
        if (before.isEmpty()) return PassResult(name, emptyList())
        val execution = RuleExecution()
        val (original, oldValid) = check(before, old, oldBrigadier, true, execution)
        val matches = original.values.flatMap { it.constructors }
        fun held(reason: String): PassResult {
            matches.forEach { it.match.refuse(reason) }
            return execution.recordIn(PassResult(name, emptyList(), skipped = listOf(reason)))
        }
        if (matches.isEmpty()) return PassResult(name, emptyList())
        if (!oldValid || original.values.any { it.packageShadow }) {
            return held("Original translation source cohort fails exact Java attribution or shadows a native package")
        }
        if (matches.any { it.edit == null }) {
            return held(if (resourceId) "Resource identifier requires a proven legal nonnull namespace/path and an immediate native String observer"
                else "Translation constructor requires a proven nonnull String key and String operands, followed immediately by a native textual observer")
        }
        val output = before.map { f ->
            val group = original.getValue(f.file)
            if (group.constructors.isEmpty()) f else {
                val edits = (group.imports + group.constructors.map { requireNotNull(it.edit) }).sortedByDescending { it.from }
                require(edits.zipWithNext().all { (a, b) -> b.to <= a.from }) { "Translation edits overlap" }
                f.copy(text = edits.fold(f.text) { acc, e -> acc.replaceRange(e.from, e.to, e.replacement) })
            }
        }
        val (emitted, targetValid) = check(output, target, targetBrigadier, false, RuleExecution())
        fun signatures(c: Checked) = c.constructors.map { it.argCount to it.observer }
        if (!targetValid || emitted.values.any { it.packageShadow || it.constructors.any { n -> n.edit == null } } ||
            original.any { (p, c) -> signatures(c) != signatures(emitted.getValue(p)) }) {
            return held("Target translation cohort failed exact constructor/observer binding; public ABI, unrelated obligations and overloads are unchanged")
        }
        val plans = before.zip(output).filter { (a, b) -> a.text != b.text }
            .map { (a, b) -> Forge1165NamespaceWriteback.Plan(a.file, a.text, b.text) }
        fun verify() {
            verifyAuthority()
            require(cohort(project) == before) { "Translation source cohort changed after attribution" }
        }
        verify()
        val io = if (write) Forge1165NamespaceWriteback().publish(plans, ::verify)
            else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(), emptyList())
        original.filterKeys { it in io.written }.values.flatMap { it.constructors }.forEach { it.match.accept() }
        val changes = plans.filter { it.path in io.written }.map {
            Change(it.path, 1, if (resourceId) "Remap closed native resource identifier" else "Remap closed native translatable constructor",
                it.before, it.after, Confidence.HIGH, selectedProfile)
        }
        execution.recordIn(PassResult(name, changes, errors = io.errors))
    } catch (e: Exception) {
        PassResult(name, emptyList(), errors = listOf(e.message ?: "Native translation contract failed"))
    }

    }

    companion object {
        private fun identity(p: Path): Identity {
            require(p.isAbsolute && p.toRealPath() == p && Files.isRegularFile(p, NOFOLLOW_LINKS)) {
                "Expected a physical translation input: $p"
            }
            val a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            return Identity(requireNotNull(a.fileKey()), a.size(), a.lastModifiedTime())
        }

        internal fun readNativeInput(p: Path, cap: Int): String {
            identity(p)
            return Files.newInputStream(p, java.nio.file.StandardOpenOption.READ, NOFOLLOW_LINKS).use {
                val bytes = it.readNBytes(cap + 1)
                require(bytes.size <= cap) { "Translation input exceeds size limit" }
                bytes.decodeToString(throwOnInvalidSequence = true)
            }
        }

        private fun nativeJar(p: Path, vararg authorized: String) {
            val stamp = identity(p)
            require(stamp.size < 40_000_000) { "Translation SDK exceeds inventory limit" }
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(p, java.nio.file.StandardOpenOption.READ, NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(65_536)
                var count = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    require(count <= stamp.size) { "Translation SDK changed during read" }
                    digest.update(buffer, 0, n)
                }
                require(count == stamp.size)
            }
            require(HexFormat.of().formatHex(digest.digest()) in authorized && identity(p) == stamp) {
                "Translation SDK does not match independently pinned official producer"
            }
            JarFile(p.toFile(), false).use {
                val m = it.manifest?.mainAttributes
                require(m?.getValue("Class-Path") == null && m?.getValue("Multi-Release") == null) {
                    "Indirect or multi-release translation SDK is not accepted"
                }
            }
        }


        internal fun openNativeValuePair(source: Path, target: Path): () -> Unit {
            val identities = listOf(source, target).associateWith(::identity)
            val verify = {
                require(identities.all { (file, original) -> identity(file) == original }) {
                    "Native value SDK pair drifted"
                }
                nativeJar(source, oldSha, restoredMcpSha)
                nativeJar(target, targetSha)
            }
            verify()
            return verify
        }

        // These pairs do not authorize any Minecraft classes. The three additional releases
        // are proven only for logical threads, not for the marker or standalone reader profiles.
        private val fmlUniversals = arrayOf(
            "03c6e60ddf0e8e340af61ba744677533438c3ac2b314d76ac1cec0eb9f2c5a26",
            "56d2b1501c74638f07162904e61b6bdd5312f27a3ad1f1f72d40b3818ce08ed7",
        )
        private val logicalThreadUniversals = fmlUniversals + arrayOf(
            "a546924565033325830fd0a2f6f79ab5f811624fb9e39e1033f49a69b5ca3b17", // 36.1.0
            "d131b84beeb928e02e198b5c03d5bf9d2408af971d9aeda9ec93a8ca05682f47", // 36.2.20
            "2c7039052de2a902360ab1372e3ce971533017ac0bfa8a4d91c16b62109f00ed", // 36.2.33
        )

        internal fun openNativeFmlComponents(source: Path, target: Path): () -> Unit =
            openPinnedFmlComponents(source, target, fmlUniversals)

        internal fun openNativeLogicalThreadComponents(source: Path, target: Path): () -> Unit =
            openPinnedFmlComponents(source, target, logicalThreadUniversals)

        private fun openPinnedFmlComponents(source: Path, target: Path, allowed: Array<String>): () -> Unit {
            val identities = listOf(source, target).associateWith(::identity)
            val verify = {
                require(identities.all { (file, original) -> identity(file) == original }) {
                    "Forge FML component input drifted"
                }
                nativeJar(source, *allowed)
                nativeJar(target, "153b749d275030f791f6293120f58c7ac24daf58f216cb31a4a52da335600b69")
            }
            verify()
            return verify
        }

        internal fun openNativeModBusComponents(
            source: Path, target: Path, sourceBus: Path, targetBus: Path,
        ): () -> Unit {
            val fml = openNativeFmlComponents(source, target)
            val buses = listOf(sourceBus, targetBus).associateWith(::identity)
            val verify = {
                fml()
                require(buses.all { (path, original) -> identity(path) == original }) { "EventBus input drifted" }
                nativeJar(sourceBus, "8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e")
                nativeJar(targetBus, "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9")
            }
            verify()
            return verify
        }

        // Forge 40 split the configuration event from FMLCore into the Forge universal.
        internal fun openNativeConfigComponents(
            source: Path, target: Path, sourceBus: Path, targetBus: Path, targetEvents: Path,
        ): () -> Unit {
            val buses = openNativeModBusComponents(source, target, sourceBus, targetBus)
            val initial = identity(targetEvents)
            val verify = {
                buses()
                require(identity(targetEvents) == initial) { "Configuration event input drifted" }
                nativeJar(targetEvents, "593a438cd5bb93c6165a969d9a508a77d37ef22855ee8fa7c17c8a1a2ee84697")
            }
            verify()
            return verify
        }

        internal fun openNativeConfigContextComponents(
            source: Path, target: Path, sourceBus: Path, targetBus: Path, targetEvents: Path, targetLanguage: Path,
            sourceLibraries: List<Path>, targetLibraries: List<Path>,
        ): () -> Unit {
            val components = openNativeConfigComponents(source, target, sourceBus, targetBus, targetEvents)
            // Optional closed pairs: NightConfig core, Commons Lang and Guava used by stock spec declarations.
            val old = listOf(
                "14e9554e9c48abfe7449e4451e597bfc0d85074fc6c80a377488c067c313fd7c",
                "8ac96fc686512d777fca85e144f196cd7cfe0c0aec23127229497d1a38ff651c",
                "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480",
            )
            val next = listOf(
                "1bc71c67b54ba9c8e5030b3ddaef7dee16ae43fee6850368f76b0cffef819700",
                "d919d904486c037f8d193412da0c92e22a9fa24230b9d67a57855c5c31c7e94e",
                "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9",
            )
            require(sourceLibraries.size == targetLibraries.size &&
                (sourceLibraries.isEmpty() || sourceLibraries.size == old.size))
            val libraries = (sourceLibraries.zip(old) + targetLibraries.zip(next)).map { (path, sha) ->
                Triple(path, identity(path), sha)
            }
            val initial = identity(targetLanguage)
            val verify = {
                components()
                require(identity(targetLanguage) == initial) { "Configuration language input drifted" }
                nativeJar(targetLanguage, "f159657015dcd6512f68d2e589ba81aa94288a0a63c2fe5be7baa443ce9ffac3")
                for ((path, stamp, sha) in libraries) {
                    require(identity(path) == stamp) { "Configuration declaration library drifted" }
                    nativeJar(path, sha)
                }
            }
            verify()
            return verify
        }

        internal fun openNativeComponentInputs(source: Path, target: Path,
            sourceBrigadier: Path, targetBrigadier: Path): () -> Unit {
            val sdk = openNativeValuePair(source, target)
            val dependencies = listOf(sourceBrigadier, targetBrigadier).associateWith(::identity)
            val verify = {
                sdk()
                require(dependencies.all { (p, stamp) -> identity(p) == stamp }) {
                    "Component Brigadier dependency drifted"
                }
                nativeJar(sourceBrigadier, oldBrigadierSha)
                nativeJar(targetBrigadier, targetBrigadierSha)
            }
            verify()
            return verify
        }

        const val profile = "forge-native-java-translatable-constructor-v1"
        const val resourceProfile = "forge-native-java-resource-id-observation-v1"
        private const val oldResourceType = "net.minecraft.util.ResourceLocation"
        private const val targetResourceType = "net.minecraft.resources.ResourceLocation"
        private const val restoredMcpSha = "148f6c10939834d5668c5a1f4272446227704b89b7b34027521908f0502f7cb0"
        private val validResourceNamespace = Regex("[a-z0-9_.-]+")
        private val validResourcePath = Regex("[a-z0-9_./-]*")
        private val validCompleteResource = Regex("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+")
        private val decimalPrimitiveTypes = setOf(
            javax.lang.model.type.TypeKind.BYTE, javax.lang.model.type.TypeKind.SHORT,
            javax.lang.model.type.TypeKind.INT, javax.lang.model.type.TypeKind.LONG,
        )
        private const val oldType = "net.minecraft.util.text.TranslationTextComponent"
        private const val targetType = "net.minecraft.network.chat.TranslatableComponent"
        private const val oldSha = "f5a7d9495860c44d6c33e54d3251b91f861994ec999f14fe4b4298e49c2fe88c"
        private const val oldBrigadierSha = "296b69b63f3d2a2092bf94fa12add4deb89e7d1f977157f7ee1b6b6d0fd52a58"
        private const val targetBrigadierSha = "edc4926aa4b49010f6e7ac46efd623fb38f9517344d26f6251d79a26a9738c0b"
        private const val targetSha = "3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5"
    }
}

package com.modporter.rules.forge1165to1182

import com.github.javaparser.ast.AccessSpecifier
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Static packed-coordinate keys and closed private final-enum axes; no world dispatch is inferred. */
internal class Forge1165PackedLightKeyPass private constructor(private val marker: Path, private val family: Family) : Pass {
    private enum class Family { PACKED, DIRECTION, FLUID }
    private val direction get() = family == Family.DIRECTION
    private val fluid get() = family == Family.FLUID
    override val name = when (family) {
        Family.PACKED -> "Forge native packed light-cache keys opt-in"
        Family.DIRECTION -> "Forge native final Direction step axes opt-in"
        Family.FLUID -> "Forge native EMPTY FluidState identity opt-in"
    }
    // Attribute the untouched original before other Java passes introduce target-only types.
    override val order = 0
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class Edit(val start: Int, val end: Int, val from: String, val to: String)
    private data class Output(val source: Path, val before: String, val after: String, val count: Int,
        val fluidComparisons: List<Pair<com.sun.source.tree.Tree.Kind, Boolean>> = emptyList())
    private class Input(val path: Path, val raw: String) : SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
        override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = raw
    }

    private fun process(projectDir: Path, apply: Boolean): PassResult = try {
        val manifest = read(marker, 16384)
        val selectedProfile = when (family) {
            Family.PACKED -> profile
            Family.DIRECTION -> directionProfile
            Family.FLUID -> fluidProfile
        }
        val lines = manifest.removeSuffix("\n").split('\n')
        require(lines.size in 3..4 && lines[0] == selectedProfile) { "Packed-key profile requires physical old/new named SDK paths" }
        val old = Path.of(lines[1])
        val pair = Forge1165To1182PinnedSdkPair.open(old, Path.of(lines[2]))
        val support = lines.getOrNull(3)?.let { Forge1165To1182PinnedSdkPair.PackedKeySupport.open(Path.of(it)) }
        val target = pair.targetSolver().solveType(if (direction) targetDirection else if (fluid) newFluid.owner else targetOwner)
        if (direction) {
            require(target.isEnum && target.asEnum().enumConstants.map { it.name }.toSet() == nativeDirections &&
                directionAxes.values.all { axis -> target.declaredMethods.count {
                    it.name == axis && !it.isStatic && !it.isAbstract && it.accessSpecifier() == AccessSpecifier.PUBLIC &&
                        it.toAst().isEmpty && it.toDescriptor() == "()I"
                } == 1 }) { "Missing exact target native Direction axes" }
        } else if (fluid) {
            require(target.declaredMethods.count {
                it.name == newFluid.getter && !it.isStatic && it.accessSpecifier() == AccessSpecifier.PUBLIC &&
                    it.toAst().isEmpty && it.toDescriptor() == "()Lnet/minecraft/world/level/material/FluidState;"
            } == 1) { "Missing target native default FluidState ABI" }
        } else {
            require(target.declaredMethods.count {
                it.name == "asLong" && it.isStatic && it.accessSpecifier() == AccessSpecifier.PUBLIC &&
                    it.toAst().isEmpty && it.toDescriptor() == "(III)J"
            } == 1) { "Missing the exact target static packed key ABI" }
        }
        val src = projectDir.toAbsolutePath().normalize().resolve("src/main/java")
        val all = snapshot(src)
        val plan = if (fluid) {
            if (all.values.any { it.contains(oldFluid.fluids) && it.contains(oldFluid.getter) })
                inspect(all, listOfNotNull(old, support?.file)) else null
        } else if (direction) {
            if (all.values.any { it.contains(oldDirection) && Regex("\\b(?:getXOffset|getYOffset|getZOffset)\\s*[(]").containsMatchIn(it) })
                inspect(all, listOfNotNull(old, support?.file)) else null
        } else if (all.values.none { Regex("\\bpack\\s*[(]").containsMatchIn(it) && it.contains(oldOwner) }) null else
            inspect(all, listOfNotNull(old, support?.file))
        if (direction && plan != null) verifyDirectionTarget(plan, listOfNotNull(Path.of(lines[2]), support?.file))
        if (fluid && plan != null) verifyFluidTarget(plan, listOfNotNull(Path.of(lines[2]), support?.file))
        pair.revalidate()
        support?.revalidate()
        require(manifest == read(marker, 16384) && all == snapshot(src)) { "Packed-key attribution preimage drift" }
        if (plan == null) PassResult(name, emptyList()) else {
            if (apply) replace(plan.source, plan.before, plan.after)
            PassResult(name, listOf(Change(plan.source, 1,
                if (fluid) "Preserve ${plan.count} private native EMPTY FluidState reference comparisons" else
                    if (direction) "Migrate ${plan.count} exact final Direction axis reads" else
                    "Migrate ${plan.count} exact type-qualified static packed-coordinate calls",
                plan.before, plan.after, Confidence.HIGH, if (fluid) "forge-empty-fluid-identity-v1" else if (direction) "forge-native-direction-axes-v1" else "forge-packed-light-key-v1")))
        }
    } catch (e: IOException) {
        hold("Packed-key evidence unreadable: ${e.javaClass.simpleName}")
    } catch (e: RuntimeException) {
        hold(e.message ?: "Could not attribute the packed-key source cohort")
    }

    private fun snapshot(root: Path): Map<Path, String> {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Expected physical Java source root" }
        var total = 0
        val files = linkedMapOf<Path, String>()
        Files.walk(root.parent.parent).use { paths ->
            paths.sorted().forEach { f ->
                require(!Files.isSymbolicLink(f)) { "Symbolic link in packed-key source cohort" }
                val ext = f.fileName.toString().substringAfterLast('.', "")
                if (Files.isRegularFile(f, NOFOLLOW_LINKS) && ext in setOf("java", "kt", "scala", "groovy")) {
                    require(ext == "java" && f.startsWith(root)) { "Untracked code source root in packed-key profile" }
                    val s = read(f, 1048576)
                    total += s.length
                    require(files.size < 256 && total <= 8388608) { "Packed-key source cohort exceeds limits" }
                    files[f] = s
                }
            }
        }
        return files
    }

    private fun inspect(files: Map<Path, String>, classpath: List<Path>): Output? {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Packed-key attribution requires JDK 17 javac" }
        val diagnostic = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostic, null, Charsets.UTF_8).use { manager ->
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath)
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val task = compiler.getTask(null, manager, diagnostic, listOf("-proc:none", "--release", "17"),
                null, files.map { (p, raw) -> Input(p, raw) }) as JavacTask
            val units = task.parse().toList()
            task.analyze().toList()
            require(diagnostic.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) {
                "Cannot prove complete original javac attribution; packed-key writes withheld"
            }
            val trees = Trees.instance(task)
            if (fluid) return inspectFluid(files, units, task, trees)
            if (direction) return inspectDirection(files, units, task, trees)
            val pos = trees.sourcePositions
            val sourceOwner = requireNotNull(task.elements.getTypeElement(oldOwner))
            val out = mutableListOf<Output>()
            for (u in units) {
                val pkg = u.packageName?.toString().orEmpty()
                require(listOf("net.minecraft", "net.minecraftforge").none { pkg == it || pkg.startsWith("$it.") }) {
                    "Authored source shadows a protected stock Java package"
                }
                val imported = u.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == oldOwner } ?: continue
                val f = Path.of(u.sourceFile.toUri())
                val raw = files.getValue(f)
                val sites = mutableListOf<Edit>()
                val qualifiers = mutableSetOf<Long>()
                val identifiers = mutableSetOf<Long>()
                var nonMatchingOwner = false
                val inspect = object : TreePathScanner<Unit, Unit>() {
                    override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                        if (node.name.contentEquals("BlockPos")) identifiers += pos.getStartPosition(u, node)
                        super.visitIdentifier(node, unused)
                    }

                    override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                        val select = node.methodSelect as? MemberSelectTree
                        if (select != null && select.identifier.contentEquals("pack") && select.expression is IdentifierTree &&
                            (select.expression as IdentifierTree).name.contentEquals("BlockPos")) {
                            val sp = TreePath(currentPath, select)
                            val receiver = trees.getElement(TreePath(sp, select.expression))
                            val method = trees.getElement(sp) as? ExecutableElement
                            if (receiver !is TypeElement || receiver != sourceOwner || method == null || method.enclosingElement != sourceOwner ||
                                !method.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC)) ||
                                method.parameters.map { it.asType().kind } != listOf(TypeKind.INT, TypeKind.INT, TypeKind.INT) ||
                                method.returnType.kind != TypeKind.LONG || node.typeArguments.isNotEmpty()) {
                                nonMatchingOwner = true
                            } else {
                                qualifiers += pos.getStartPosition(u, select.expression)
                                val end = pos.getEndPosition(u, select).toInt()
                                sites += edit(raw, end - 4, end, "pack", "asLong")
                            }
                        }
                        super.visitMethodInvocation(node, unused)
                    }
                }
                inspect.scan(u, Unit)
                require(!nonMatchingOwner) { "Packed-key receiver is a value or does not resolve to the exact native type" }
                if (sites.isEmpty()) continue
                require(identifiers == qualifiers && u.imports.none {
                    it.isStatic && it.qualifiedIdentifier.toString().startsWith("$oldOwner.")
                }) { "Other BlockPos uses require an independent migration before this import may move" }
                val imp = imported.qualifiedIdentifier
                sites += edit(raw, pos.getStartPosition(u, imp).toInt(), pos.getEndPosition(u, imp).toInt(), oldOwner, targetOwner)
                val ordered = sites.sortedBy { it.start }
                require(ordered.zipWithNext().none { (a,b) -> a.end > b.start })
                val text = StringBuilder(raw)
                for (e in ordered.asReversed()) text.replace(e.start,e.end,e.to)
                out += Output(f, raw, text.toString(), qualifiers.size)
            }
            require(out.size <= 1) { "Packed-key edits in multiple units require a transactional source writer" }
            return out.singleOrNull()
        }
    }

    private fun inspectDirection(
        files: Map<Path, String>, units: List<com.sun.source.tree.CompilationUnitTree>, task: JavacTask, trees: Trees,
    ): Output? {
        val old = requireNotNull(task.elements.getTypeElement(oldDirection))
        require(old.kind == javax.lang.model.element.ElementKind.ENUM && Modifier.FINAL in old.modifiers) {
            "Expected the exact final old Direction enum"
        }
        val pos = trees.sourcePositions
        val protected = listOf("net.minecraft", "net.minecraftforge")
        require(units.none { u ->
            val pkg = u.packageName?.toString().orEmpty()
            protected.any { pkg == it || pkg.startsWith("$it.") }
        }) { "Authored source shadows a protected stock Java package" }

        val candidate = units.filter { u ->
            u.imports.any { !it.isStatic && it.qualifiedIdentifier.toString() == oldDirection } &&
                Regex("\\b(?:getXOffset|getYOffset|getZOffset)\\s*[(]").containsMatchIn(files.getValue(Path.of(u.sourceFile.toUri())))
        }
        require(candidate.size <= 1) { "Direction edits in multiple units require a transactional source writer" }
        val unit = candidate.singleOrNull() ?: return null
        val f = Path.of(unit.sourceFile.toUri())
        val raw = files.getValue(f)
        val imp = unit.imports.single { !it.isStatic && it.qualifiedIdentifier.toString() == oldDirection }.qualifiedIdentifier
        require(unit.imports.none { it.isStatic && it.qualifiedIdentifier.toString().startsWith("$oldDirection.") }) {
            "Unported static Direction import would change binding"
        }
        val params = mutableSetOf<javax.lang.model.element.VariableElement>()
        val movedMethods = mutableSetOf<ExecutableElement>()
        val approvedTypes = mutableSetOf<Long>()
        var movedOwner: TypeElement? = null

        // The initial source slice moves only direct Direction-typed parameters in an
        // original, non-inheriting authored class. No authored override ABI is assumed.
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMethod(node: com.sun.source.tree.MethodTree, unused: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement
                if (method != null) for ((i, par) in node.parameters.withIndex()) {
                    val v = method.parameters[i]
                    if (!task.types.isSameType(v.asType(), old.asType())) continue
                    val owner = method.enclosingElement as? TypeElement ?: error("Non-class Direction declaration")
                    require(owner.superclass.toString() == "java.lang.Object" && owner.interfaces.isEmpty() &&
                        method.kind == javax.lang.model.element.ElementKind.METHOD && method.typeParameters.isEmpty() &&
                        method.annotationMirrors.isEmpty() && !method.isVarArgs && node.body != null &&
                        par.type is IdentifierTree && (par.type as IdentifierTree).name.contentEquals("Direction") &&
                        (movedOwner == null || movedOwner == owner)) { "Direction parameter has an unsupported authored ABI" }
                    movedOwner = owner
                    params += v
                    movedMethods += method
                    approvedTypes += pos.getStartPosition(unit, par.type)
                }
                super.visitMethod(node, unused)
            }
        }.scan(unit, Unit)
        require(params.isNotEmpty()) { "No closed native Direction parameter declarations" }

        val edits = mutableListOf<Edit>()
        val approvedUses = mutableSetOf<Long>()
        val seenUses = mutableSetOf<Long>()
        val seenTypes = mutableSetOf<Long>()
        for (u in units) object : TreePathScanner<Unit, Unit>() {
            override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                if (u == unit) {
                    val el = trees.getElement(currentPath)
                    if (el == old) seenTypes += pos.getStartPosition(u, node)
                    if (el in params) seenUses += pos.getStartPosition(u, node)
                }
                super.visitIdentifier(node, unused)
            }

            override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                val selection = node.methodSelect
                val selector = TreePath(currentPath, selection)
                val method = trees.getElement(selector) as? ExecutableElement
                if (method in movedMethods) {
                    require(u == unit && selection is MemberSelectTree && selection.expression.toString() == "this") {
                        "Direction-taking public overload is used outside its closed source slice"
                    }
                    for ((i,a) in node.arguments.withIndex()) {
                        if (!task.types.isSameType(method!!.parameters[i].asType(), old.asType())) continue
                        require(a is IdentifierTree && trees.getElement(TreePath(currentPath, a)) in params) {
                            "Unported Direction argument to local overload"
                        }
                        approvedUses += pos.getStartPosition(u, a)
                    }
                }
                if (u == unit && selection is MemberSelectTree && selection.identifier.toString() in directionAxes &&
                    method?.enclosingElement == old) {
                    val receiver = selection.expression
                    require(receiver is IdentifierTree && trees.getElement(TreePath(selector, receiver)) in params &&
                        method.parameters.isEmpty() && method.returnType.kind == TypeKind.INT &&
                        Modifier.PUBLIC in method.modifiers && Modifier.STATIC !in method.modifiers &&
                        node.arguments.isEmpty() && node.typeArguments.isEmpty()) {
                        "Unproved Direction axis receiver or method shape"
                    }
                    approvedUses += pos.getStartPosition(u, receiver)
                    val end = pos.getEndPosition(u, selection).toInt()
                    val oldName = selection.identifier.toString()
                    edits += edit(raw, end - oldName.length, end, oldName, directionAxes.getValue(oldName))
                }
                super.visitMethodInvocation(node, unused)
            }

            override fun visitMemberReference(node: com.sun.source.tree.MemberReferenceTree, unused: Unit?) {
                require(trees.getElement(currentPath) !in movedMethods) { "Method reference to a Direction-taking authored overload" }
                super.visitMemberReference(node, unused)
            }

            override fun visitMethod(node: com.sun.source.tree.MethodTree, unused: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement
                val owner = method?.enclosingElement as? TypeElement
                if (method != null && owner != null && method !in movedMethods) {
                    require(movedMethods.none { task.elements.overrides(method, it, owner) }) {
                        "Another authored Java declaration overrides the Direction-taking ABI"
                    }
                }
                super.visitMethod(node, unused)
            }
        }.scan(u, Unit)

        require(edits.isNotEmpty() && seenTypes == approvedTypes && seenUses == approvedUses) {
            "Other Direction uses require an independent migration before this import may move"
        }
        val count = edits.size
        require(movedMethods.all { Modifier.PRIVATE in it.modifiers }) {
            "Read-only Direction finding: $count stock axis calls in an externally visible signature; " +
                "complete consumer closure is not established, source unchanged"
        }
        edits += edit(raw, pos.getStartPosition(unit, imp).toInt(), pos.getEndPosition(unit, imp).toInt(), oldDirection, targetDirection)
        val ordered = edits.sortedBy { it.start }
        require(ordered.zipWithNext().none { (a,b) -> a.end > b.start })
        val output = StringBuilder(raw)
        for (e in ordered.asReversed()) output.replace(e.start,e.end,e.to)
        return Output(f, raw, output.toString(), count)
    }

    /** Prove the actual staged single Java unit and every target axis with the pinned named target. */
    private fun verifyDirectionTarget(plan: Output, classpath: List<Path>) {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { manager ->
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath)
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val task = compiler.getTask(null, manager, diagnostics, listOf("-proc:none", "--release", "17"),
                null, listOf(Input(plan.source, plan.after))) as JavacTask
            val unit = task.parse().single()
            task.analyze().toList()
            require(diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) {
                "Complete staged target Java unit does not attribute against the stock SDK; source unchanged"
            }
            val owner = requireNotNull(task.elements.getTypeElement(targetDirection))
            require(owner.kind == javax.lang.model.element.ElementKind.ENUM && Modifier.FINAL in owner.modifiers)
            val trees = Trees.instance(task)
            var count = 0
            object : TreePathScanner<Unit, Unit>() {
                override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                    val select = node.methodSelect as? MemberSelectTree
                    if (select != null && select.identifier.toString() in directionAxes.values) {
                        val m = trees.getElement(TreePath(currentPath, select)) as? ExecutableElement
                        if (m?.enclosingElement == owner && m.parameters.isEmpty() && m.returnType.kind == TypeKind.INT &&
                            Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers) count++
                    }
                    super.visitMethodInvocation(node, unused)
                }
            }.scan(unit, Unit)
            require(count == plan.count) { "Staged Direction calls no longer bind to the exact target enum; source unchanged" }
        }
    }

    private data class FluidNames(val fluids: String, val owner: String, val state: String, val getter: String)
    private data class FluidShape(val fluidImport: com.sun.source.tree.Tree, val stateImport: com.sun.source.tree.Tree,
        val selector: MemberSelectTree, val comparisons: List<Pair<com.sun.source.tree.Tree.Kind, Boolean>>)

    private fun proveFluidUnit(
        unit: com.sun.source.tree.CompilationUnitTree, task: JavacTask, trees: Trees, names: FluidNames,
    ): FluidShape {
        val pos = trees.sourcePositions
        val fluids = requireNotNull(task.elements.getTypeElement(names.fluids))
        val owner = requireNotNull(task.elements.getTypeElement(names.owner))
        val state = requireNotNull(task.elements.getTypeElement(names.state))
        require(listOf("net.minecraft", "net.minecraftforge").none { prefix ->
            unit.packageName?.toString().orEmpty().let { it == prefix || it.startsWith("$prefix.") }
        }) { "Authored package shadows the native Fluid types" }
        val fi = requireNotNull(unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == names.fluids })
        val si = requireNotNull(unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == names.state })
        require(unit.imports.none { it.isStatic && it.qualifiedIdentifier.toString().startsWith("${names.fluids}.") }) {
            "Unported static Fluids import would change binding"
        }
        val fields = mutableListOf<Pair<javax.lang.model.element.VariableElement, MemberSelectTree>>()
        val approvedTypes = mutableSetOf<Long>()
        val permittedFluidQualifiers = mutableSetOf<Long>()
        val methodParams = mutableSetOf<javax.lang.model.element.VariableElement>()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitVariable(v: com.sun.source.tree.VariableTree, unused: Unit?) {
                val f = trees.getElement(currentPath) as? javax.lang.model.element.VariableElement
                val init = v.initializer as? MethodInvocationTree
                val sel = init?.methodSelect as? MemberSelectTree
                if (f != null && f.kind == javax.lang.model.element.ElementKind.FIELD && sel != null &&
                    sel.identifier.contentEquals(names.getter)) {
                    val ip = TreePath(currentPath, init)
                    val sp = TreePath(ip, sel)
                    val call = trees.getElement(sp) as? ExecutableElement
                    val recv = sel.expression as? MemberSelectTree
                    val head = recv?.expression as? IdentifierTree
                    val fp = if (recv == null) null else TreePath(sp, recv)
                    val empty = fp?.let { trees.getElement(it) } as? javax.lang.model.element.VariableElement
                    if (call?.enclosingElement == owner && empty?.enclosingElement == fluids) {
                        require(recv!!.identifier.contentEquals("EMPTY") && head != null &&
                            trees.getElement(TreePath(fp!!, head)) == fluids &&
                            empty.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)) &&
                            task.types.isSameType(empty.asType(), owner.asType()) &&
                            call.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.FINAL)) && Modifier.STATIC !in call.modifiers &&
                            call.parameters.isEmpty() && init!!.arguments.isEmpty() && init.typeArguments.isEmpty() &&
                            task.types.isSameType(call.returnType, state.asType()) && task.types.isSameType(f.asType(), state.asType())) {
                            "EMPTY field or default-state getter lacks the exact native identity contract"
                        }
                        require(f.modifiers.containsAll(setOf(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL))) {
                            "Read-only Fluid identity finding: native EMPTY default-state sentinel is externally visible; source unchanged"
                        }
                        require(v.type is IdentifierTree) { "Unsupported FluidState declaration shape" }
                        approvedTypes += pos.getStartPosition(unit, v.type)
                        permittedFluidQualifiers += pos.getStartPosition(unit, head)
                        fields += f to sel
                    }
                }
                super.visitVariable(v, unused)
            }

            override fun visitMethod(m: com.sun.source.tree.MethodTree, unused: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement
                if (method != null) for ((i, p) in method.parameters.withIndex()) if (task.types.isSameType(p.asType(), state.asType())) {
                    require(Modifier.PRIVATE in method.modifiers && method.returnType.kind == TypeKind.BOOLEAN &&
                        method.annotationMirrors.isEmpty() && !method.isVarArgs && m.body != null &&
                        p.enclosingElement == method && m.parameters[i].type is IdentifierTree) {
                        "FluidState parameter is outside the private boolean identity closure"
                    }
                    methodParams += p
                    approvedTypes += pos.getStartPosition(unit, m.parameters[i].type)
                }
                super.visitMethod(m, unused)
            }
        }.scan(unit, Unit)
        val (field, getter) = fields.singleOrNull() ?: error("No unique exact native EMPTY sentinel")
        require(methodParams.isNotEmpty()) { "No private FluidState identity comparison" }

        val comparisons = mutableListOf<Pair<com.sun.source.tree.Tree.Kind, Boolean>>()
        val permittedUses = mutableSetOf<Long>()
        val actualUses = mutableSetOf<Long>()
        val actualTypeUses = mutableSetOf<Long>()
        val actualFluidsQualifiers = mutableSetOf<Long>()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitBinary(node: com.sun.source.tree.BinaryTree, unused: Unit?) {
                val k = node.kind
                if (k == com.sun.source.tree.Tree.Kind.EQUAL_TO || k == com.sun.source.tree.Tree.Kind.NOT_EQUAL_TO) {
                    val a = node.leftOperand
                    val b = node.rightOperand
                    if (a is IdentifierTree && b is IdentifierTree) {
                        val ea = trees.getElement(TreePath(currentPath, a))
                        val eb = trees.getElement(TreePath(currentPath, b))
                        if ((ea == field && eb in methodParams) || (eb == field && ea in methodParams)) {
                            permittedUses += pos.getStartPosition(unit, a)
                            permittedUses += pos.getStartPosition(unit, b)
                            comparisons += k to (ea == field)
                        }
                    }
                }
                super.visitBinary(node, unused)
            }

            override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                val element = trees.getElement(currentPath)
                if (element == field || element in methodParams) actualUses += pos.getStartPosition(unit, node)
                if (element == state) actualTypeUses += pos.getStartPosition(unit, node)
                if (element == fluids) actualFluidsQualifiers += pos.getStartPosition(unit, node)
                super.visitIdentifier(node, unused)
            }

            override fun visitMemberSelect(node: MemberSelectTree, unused: Unit?) {
                require(trees.getElement(currentPath) != field) { "Unported qualified use of the private EMPTY sentinel" }
                super.visitMemberSelect(node, unused)
            }
        }.scan(unit, Unit)
        require(comparisons.isNotEmpty() && actualUses == permittedUses && actualTypeUses == approvedTypes &&
            actualFluidsQualifiers == permittedFluidQualifiers) {
            "FluidState or Fluids has another use; only closed ==/!= reference identity is supported"
        }
        return FluidShape(fi.qualifiedIdentifier, si.qualifiedIdentifier, getter, comparisons)
    }

    private fun inspectFluid(files: Map<Path, String>, units: List<com.sun.source.tree.CompilationUnitTree>,
                             task: JavacTask, trees: Trees): Output? {
        require(units.none { u ->
            val pkg = u.packageName?.toString().orEmpty()
            listOf("net.minecraft", "net.minecraftforge").any { pkg == it || pkg.startsWith("$it.") }
        }) { "Authored source shadows the native Fluid types" }
        val candidates = units.filter {
            it.imports.any { imp -> !imp.isStatic && imp.qualifiedIdentifier.toString() == oldFluid.fluids } &&
            files.getValue(Path.of(it.sourceFile.toUri())).contains("getDefaultState")
        }
        require(candidates.size <= 1) { "Fluid identity edits in multiple Java units require a transactional source writer" }
        val u = candidates.singleOrNull() ?: return null
        val f = Path.of(u.sourceFile.toUri())
        val raw = files.getValue(f)
        val pos = trees.sourcePositions
        val shape = proveFluidUnit(u, task, trees, oldFluid)
        val end = pos.getEndPosition(u, shape.selector).toInt()
        val edits = listOf(
            edit(raw, pos.getStartPosition(u, shape.fluidImport).toInt(), pos.getEndPosition(u, shape.fluidImport).toInt(),
                 oldFluid.fluids, newFluid.fluids),
            edit(raw, pos.getStartPosition(u, shape.stateImport).toInt(), pos.getEndPosition(u, shape.stateImport).toInt(),
                 oldFluid.state, newFluid.state),
            edit(raw, end - oldFluid.getter.length, end, oldFluid.getter, newFluid.getter)
        ).sortedByDescending { it.start }
        val changed = StringBuilder(raw)
        for (e in edits) changed.replace(e.start, e.end, e.to)
        return Output(f, raw, changed.toString(), shape.comparisons.size, shape.comparisons)
    }

    private fun verifyFluidTarget(plan: Output, classpath: List<Path>) {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { manager ->
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath)
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val task = compiler.getTask(null, manager, diagnostics, listOf("-proc:none", "--release", "17"),
                null, listOf(Input(plan.source, plan.after))) as JavacTask
            val unit = task.parse().single()
            task.analyze().toList()
            require(diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) {
                "Complete staged target Fluid identity unit does not attribute; source unchanged"
            }
            require(proveFluidUnit(unit, task, Trees.instance(task), newFluid).comparisons == plan.fluidComparisons) {
                "Target Fluid identity operands or comparison operator drift; source unchanged"
            }
        }
    }

    private fun edit(s: String, a: Int, b: Int, before: String, after: String): Edit {
        require(a >= 0 && b > a && b <= s.length && s.substring(a,b) == before) { "Packed-key source spelling or preimage differs" }
        return Edit(a,b,before,after)
    }

    private fun replace(source: Path, before: String, after: String) {
        val temp = Files.createTempFile(source.parent, ".packed-key-traits-", ".java.tmp")
        try {
            Files.writeString(temp, after, NOFOLLOW_LINKS, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            val posix = Files.getFileAttributeView(source, java.nio.file.attribute.PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            if (posix != null) Files.setPosixFilePermissions(temp, posix.readAttributes().permissions())
            require(source.toRealPath() == source && read(source, 1048576) == before) { "Native packed-key preimage drift before replace" }
            Files.move(temp, source, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun read(path: Path, limit: Int): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) { "Expected physical packed-key source/input" }
        val bytes = Files.newInputStream(path, StandardOpenOption.READ, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "Packed-key input exceeds scope limit" }
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
    private fun hold(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    companion object {
        private const val oldOwner = "net.minecraft.util.math.BlockPos"
        private const val targetOwner = "net.minecraft.core.BlockPos"
        const val profile = "native-packed-light-key-v1"
        private const val oldDirection = "net.minecraft.util.Direction"
        private const val targetDirection = "net.minecraft.core.Direction"
        private val directionAxes = mapOf("getXOffset" to "getStepX", "getYOffset" to "getStepY", "getZOffset" to "getStepZ")
        private val nativeDirections = setOf("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST")
        const val directionProfile = "native-direction-step-v1"
        private val oldFluid = FluidNames("net.minecraft.fluid.Fluids", "net.minecraft.fluid.Fluid",
            "net.minecraft.fluid.FluidState", "getDefaultState")
        private val newFluid = FluidNames("net.minecraft.world.level.material.Fluids", "net.minecraft.world.level.material.Fluid",
            "net.minecraft.world.level.material.FluidState", "defaultFluidState")
        const val fluidProfile = "native-empty-fluid-identity-v1"
        fun optIn(marker: Path?) = marker?.toAbsolutePath()?.normalize()?.let { Forge1165PackedLightKeyPass(it, Family.PACKED) }
        fun directionOptIn(marker: Path?) = marker?.toAbsolutePath()?.normalize()?.let { Forge1165PackedLightKeyPass(it, Family.DIRECTION) }
        fun fluidOptIn(marker: Path?) = marker?.toAbsolutePath()?.normalize()?.let { Forge1165PackedLightKeyPass(it, Family.FLUID) }
    }
}

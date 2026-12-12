package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.tools.*

/**
 * Source planner for an explicit IEEP instance ABI. No writes, runtime or rule-input registration here.
 * The caller must pin the SDK, constrain the source cohort to this one complete unit, prove the
 * target ABI and perform a canonical preimage-guarded atomic replacement.
 */
internal object ForgeLegacyIeepInstancePlanner {
    data class Edit(val start: Int, val end: Int, val before: String, val after: String)
    data class Plan(val edits: List<Edit>, val reason: String? = null) {
        fun materialize(source: String): String {
            require(reason == null && edits.isNotEmpty())
            return edits.sortedByDescending { it.start }.fold(source) { current, e ->
                require(current.substring(e.start, e.end) == e.before)
                current.replaceRange(e.start, e.end, e.after)
            }
        }
    }

    enum class Abi(val version: String, bridge: String) {
        INITIAL("0.1.0", "ieepV1"),
        DIRECT("0.2.0", "ieepV2");

        val requiredRuntime = "required-after:modporter_ieep_1122_runtime@[$version]"
        val register = "modporter\$$bridge\$register"
        val lookup = "modporter\$$bridge\$lookup"
    }

    fun plan(file: Path, source: String, pinnedOldSdk: Path, abi: Abi = Abi.INITIAL): Plan {
        val requiredRuntime = abi.requiredRuntime
        val register = abi.register
        val lookup = abi.lookup
        if (abi == Abi.DIRECT && ("com.modporter.runtime" in source || "modporter_ieep_1122_runtime" in source))
            return Plan(emptyList(), "Existing runtime or dependency requires explicit composition review")
        if ("IExtendedEntityProperties" !in source) return Plan(emptyList(), "No explicit old callback import")
        if ("\\u" in source || "modporter\$" in source) return Plan(emptyList(), "Escaped or already reserved source preimage")
        val compiler = ToolProvider.getSystemJavaCompiler() ?: return Plan(emptyList(), "Full JDK required")
        val diags = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diags, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, listOf(pinnedOldSdk))
            val snapshot = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                override fun getCharContent(ignore: Boolean): CharSequence = source
            }
            val task = compiler.getTask(null, fm, diags, listOf("-proc:none", "-source", "8", "-target", "8"),
                null, listOf(snapshot)) as JavacTask
            val unit = task.parse().single()
            task.analyze()
            if (diags.diagnostics.any { it.kind == Diagnostic.Kind.ERROR }) return Plan(emptyList(), "Incomplete old SDK attribution")
            val trees = Trees.instance(task)
            val edits = mutableListOf<Edit>()
            var hold: String? = null
            var imports = 0
            var registrations = 0
            var lookups = 0
            var modHosts = 0
            var reenteredInit = false

            fun exclude(reason: String) {
                if (hold == null) hold = reason
            }
            fun edit(tree: Tree, exact: String, output: String, suffixOnly: Boolean = false) {
                val s = trees.sourcePositions.getStartPosition(unit, tree).toInt()
                val e = trees.sourcePositions.getEndPosition(unit, tree).toInt()
                val start = if (suffixOnly) e - exact.length else s
                if (s < 0 || start < s || e > source.length || e <= start ||
                    source.substring(start, e) != exact)
                    exclude("Old source span is not its authenticated exact token")
                else edits += Edit(start, e, exact, output)
            }
            fun privateFinal(type: DeclaredType?): TypeElement? {
                val e = type?.asElement() as? TypeElement ?: return null
                return e.takeIf { trees.getPath(it)?.compilationUnit === unit &&
                    it.modifiers.containsAll(listOf(Modifier.PRIVATE, Modifier.FINAL)) }
            }
            fun isOld(type: TypeElement?) =
                type?.qualifiedName?.contentEquals(oldProperty) == true && trees.getPath(type) == null

            object : TreePathScanner<Unit, Unit>() {
                override fun visitAnnotation(node: AnnotationTree, unused: Unit?) {
                    val owner = trees.getElement(TreePath(currentPath, node.annotationType)) as? TypeElement
                    if (owner?.qualifiedName?.contentEquals("net.minecraftforge.fml.common.Mod") == true) {
                        val host = currentPath.parentPath.parentPath.leaf as? ClassTree
                        modHosts++
                        if (trees.getPath(owner) != null || host == null || unit.typeDecls.none { it === host } ||
                            node.arguments.isEmpty()) {
                            exclude("Cannot bind a unique top-level stock Forge @Mod host")
                        } else {
                            val attrs = node.arguments.filterIsInstance<AssignmentTree>().associateBy { it.variable.toString() }
                            val annotationGate = attrs["useMetadata"]
                            val oldRange = attrs["acceptedMinecraftVersions"]
                            if (annotationGate != null && (annotationGate.expression as? LiteralTree)?.value != false)
                                exclude("@Mod metadata can override the exact early-runtime dependency")
                            if (oldRange != null && (oldRange.expression as? LiteralTree)?.value != "[1.12.2]")
                                exclude("Existing Forge Minecraft version range needs separate migration proof")
                            val deps = node.arguments.filterIsInstance<AssignmentTree>().filter { it.variable.toString() == "dependencies" }
                            if (deps.isEmpty()) edit(node, ")", ", dependencies = \"$requiredRuntime\")", suffixOnly = true)
                            else if (deps.size != 1 || (deps.single().expression as? LiteralTree)?.value != requiredRuntime)
                                exclude("Existing @Mod dependencies need separate exact composition proof")
                        }
                    }
                    super.visitAnnotation(node, unused)
                }

                override fun visitImport(node: ImportTree, unused: Unit?) {
                    if (!node.isStatic && node.qualifiedIdentifier.toString() == oldProperty) {
                        val target = trees.getElement(TreePath(currentPath, node.qualifiedIdentifier)) as? TypeElement
                        if (!isOld(target)) exclude("Local shadow of old Forge callback")
                        else {
                            imports++
                            edit(node.qualifiedIdentifier, oldProperty, targetProperty)
                        }
                    }
                    // The import above is the only place where the callback's fully-qualified name may be written.
                }

                override fun visitMemberSelect(node: MemberSelectTree, unused: Unit?) {
                    if (isOld(trees.getElement(currentPath) as? TypeElement)) exclude("Fully-qualified callback type outside the exact import")
                    super.visitMemberSelect(node, unused)
                }

                override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                    if (isOld(trees.getElement(currentPath) as? TypeElement)) {
                        val parent = currentPath.parentPath.leaf
                        val valid = when (parent) {
                            is ClassTree -> parent.implementsClause.any { it === node } &&
                                privateFinal(trees.getTypeMirror(currentPath.parentPath) as? DeclaredType) != null
                            is MethodTree -> parent.returnType === node && Modifier.PRIVATE in parent.modifiers.flags
                            else -> false
                        }
                        if (!valid) exclude("Escaping or unsupported standalone old callback type")
                    }
                    super.visitIdentifier(node, unused)
                }

                override fun visitMemberReference(node: MemberReferenceTree, unused: Unit?) {
                    if (node.name.contentEquals("entityInit")) reenteredInit = true
                    if (node.name.toString() in oldNames) exclude("Old property method reference has no contained invocation proof")
                    super.visitMemberReference(node, unused)
                }

                override fun visitMethod(node: MethodTree, unused: Unit?) {
                    if (node.name.toString() in oldNames) exclude("Contains an authored declaration of an old registration or lookup name")
                    super.visitMethod(node, unused)
                }

                override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                    val m = trees.getElement(currentPath) as? ExecutableElement
                    val owner = m?.enclosingElement as? TypeElement
                    val declaring = owner?.qualifiedName?.toString()
                    if (m?.simpleName?.contentEquals("entityInit") == true) reenteredInit = true
                    if (declaring == "net.minecraft.entity.DataWatcher" ||
                        m?.returnType?.toString() == "net.minecraft.entity.DataWatcher" ||
                        declaring in opaqueOwners) exclude("DataWatcher or reflective effects are outside the legacy instance scope")
                    if (declaring == entity && m?.simpleName?.toString() in nativeStateHolds)
                        exclude("Legacy persistent identity or Entity state observation is outside the proved root callback scope")
                    if (m?.simpleName?.toString() in oldNames) {
                        val n = m!!.simpleName.toString()
                        val isRegister = n == "registerExtendedProperties"
                        val args = if (isRegister) listOf(stringType, oldProperty) else listOf(stringType)
                        val returned = if (isRegister) stringType else oldProperty
                        val selector = node.methodSelect as? MemberSelectTree
                        val receiverPath = selector?.let { TreePath(TreePath(currentPath, it), it.expression) }
                        val type = receiverPath?.let { privateFinal(trees.getTypeMirror(it) as? DeclaredType) }
                        val exactReceiver = type != null && type.superclass.toString() == entity
                        val isSuper = selector?.expression?.toString() == "super"
                        val cb = node.arguments.getOrNull(1) as? NewClassTree
                        val cbType = cb?.let { privateFinal(trees.getTypeMirror(TreePath(currentPath, it)) as? DeclaredType) }
                        val enclosedCallback = cb?.classBody == null && cbType?.interfaces?.any {
                            isOld((it as? DeclaredType)?.asElement() as? TypeElement)
                        } == true
                        val key = node.arguments.firstOrNull()?.let { oldKey(TreePath(currentPath, it), trees) }
                        when {
                            declaring != entity || trees.getPath(owner) != null ||
                                m.parameters.map { it.asType().toString() } != args || m.returnType.toString() != returned ->
                                exclude("Exact old Entity method owner or descriptor not established")
                            !exactReceiver || isSuper -> exclude("Open or explicit super receiver cannot be substituted")
                            key == null || !keySyntax.matches(key) -> exclude("No narrow exact original String key")
                            isRegister && !enclosedCallback -> exclude("No directly constructed in-file exact old callback")
                            else -> {
                                edit(selector!!, n, if (isRegister) register else lookup, suffixOnly = true)
                                if (isRegister) registrations++ else lookups++
                            }
                        }
                    }
                    super.visitMethodInvocation(node, unused)
                }
            }.scan(unit, null)

            if (reenteredInit) exclude("Authored entityInit invocation or reference can repeat constructor-owned lifecycle")
            if (hold != null || imports != 1 || modHosts != 1 || registrations == 0 || lookups == 0)
                return Plan(emptyList(), hold ?: "No complete contained registration/lookup pair")
            val ordered = edits.sortedBy { it.start }
            if (ordered.zipWithNext().any { (a, b) -> a.end > b.start })
                return Plan(emptyList(), "Overlapping proof spans")
            Plan(ordered)
        }
    }


    /** Attribute the exact output before any source write; this does not execute processors or emit classes. */
    fun verifyTarget(file: Path, output: String, plan: Plan, targetClasspath: List<Path>, abi: Abi = Abi.INITIAL) {
        val requiredRuntime = abi.requiredRuntime
        val register = abi.register
        val lookup = abi.lookup
        val jdk = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A full JDK is required for target IEEP attribution" }
        val diag = DiagnosticCollector<JavaFileObject>()
        jdk.getStandardFileManager(diag, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, targetClasspath)
            val snapshot = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                override fun getCharContent(ignore: Boolean): CharSequence = output
            }
            val task = jdk.getTask(null, fm, diag, listOf("-proc:none", "-source", "8", "-target", "8"),
                null, listOf(snapshot)) as JavacTask
            val unit = task.parse().single()
            task.analyze()
            val errors = diag.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            require(errors.isEmpty()) {
                "Target javac attribution rejected the complete IEEP source (first error at line " +
                    errors.first().lineNumber + ")"
            }
            val trees = Trees.instance(task)
            var actual = 0
            var hosts = 0
            object : TreePathScanner<Unit, Unit>() {
                override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                    val method = trees.getElement(currentPath) as? ExecutableElement
                    val name = method?.simpleName?.toString()
                    if (name == register || name == lookup) {
                        val isRegister = name == register
                        checkNotNull(method)
                        val owner = method.enclosingElement as? TypeElement
                        val params = if (isRegister) listOf(stringType, targetProperty) else listOf(stringType)
                        val returns = if (isRegister) stringType else targetProperty
                        require(owner?.qualifiedName?.contentEquals(entity) == true &&
                            trees.getPath(owner) == null && Modifier.STATIC !in method.modifiers &&
                            (abi != Abi.DIRECT || method.modifiers == setOf(Modifier.PUBLIC, Modifier.FINAL)) &&
                            method.parameters.map { it.asType().toString() } == params &&
                            method.returnType.toString() == returns) {
                            "Staged IEEP invocation is not the exact non-static target Entity bridge"
                        }
                        actual++
                    }
                    super.visitMethodInvocation(node, unused)
                }

                override fun visitAnnotation(node: AnnotationTree, unused: Unit?) {
                    val type = trees.getElement(TreePath(currentPath,node.annotationType)) as? TypeElement
                    if (type?.qualifiedName?.contentEquals("net.minecraftforge.fml.common.Mod") == true) {
                        val attrs = node.arguments.filterIsInstance<AssignmentTree>()
                        val deps = attrs.singleOrNull { it.variable.toString() == "dependencies" }
                        require(trees.getPath(type) == null && (deps?.expression as? LiteralTree)?.value == requiredRuntime) {
                            "Staged IEEP host does not bind the exact native early-runtime dependency"
                        }
                        hosts++
                    }
                    super.visitAnnotation(node, unused)
                }
            }.scan(unit,null)
            require(actual == plan.edits.count { it.after == register || it.after == lookup } && hosts == 1) {
                "Exact staged IEEP bridge/host coverage was not established"
            }
        }
    }

    private fun oldKey(path: TreePath, trees: Trees): String? = when (val leaf = path.leaf) {
        is LiteralTree -> leaf.value as? String
        is ParenthesizedTree -> oldKey(TreePath(path, leaf.expression), trees)
        is BinaryTree -> if (leaf.kind == Tree.Kind.PLUS) {
            oldKey(TreePath(path, leaf.leftOperand), trees)?.let { l -> oldKey(TreePath(path, leaf.rightOperand), trees)?.let { l + it } }
        } else null
        else -> (trees.getElement(path) as? VariableElement)?.constantValue as? String
    }

    private const val oldProperty = "net.minecraftforge.common.IExtendedEntityProperties"
    private const val entity = "net.minecraft.entity.Entity"
    private const val stringType = "java.lang.String"
    private const val targetProperty = "com.modporter.runtime.forge1122.ieep.LegacyEntityProperties.IExtendedEntityProperties"
    private val oldNames = setOf("registerExtendedProperties", "getExtendedProperties")
    private val nativeStateHolds = setOf("getUniqueID", "getPersistentID", "getEntityData", "setUniqueId")
    private val opaqueOwners = setOf("java.lang.Class", "java.lang.reflect.Method", "java.lang.reflect.Field", "java.lang.invoke.MethodHandles")
    private val keySyntax = Regex("[A-Za-z][A-Za-z0-9_.:-]{0,127}")
}


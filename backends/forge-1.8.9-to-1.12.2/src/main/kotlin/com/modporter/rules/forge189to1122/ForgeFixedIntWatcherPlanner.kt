package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind
import javax.tools.*

/** Closed old int slot, not a global entity key allocator or player compatibility layer. */
internal object ForgeFixedIntWatcherPlanner {
    data class Action(val after: String, val slot: Int, val calls: Int)
    private data class Edit(val start: Int, val end: Int, val before: String, val after: String)
    private data class Site(val select: MemberSelectTree, val access: MethodInvocationTree, val slot: ExpressionTree,
                            val id: Int, val source: String, val target: String,
                            val actor: ClassTree, val method: MethodTree)

    fun prepare(file: Path, before: String, oldSdk: Path, targetSdk: Path): Action {
        require("\\u" !in before && keyName !in before) { "Escaped Java or reserved Watcher name already present" }
        val planned = analyze(file, before, oldSdk, "old") { info -> plan(info, before) }
        analyze(file, planned.after, targetSdk, "target") { info -> verify(info, planned) }
        return planned
    }

    private data class Scope(val unit: CompilationUnitTree, val trees: Trees)
    private fun <R> analyze(file: Path, text: String, sdk: Path, side: String, block: (Scope) -> R): R {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A full JDK is required for Watcher attribution" }
        val diag = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diag, null, Charsets.UTF_8).use { f ->
            f.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            f.setLocationFromPaths(StandardLocation.CLASS_PATH, listOf(sdk))
            val src = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                override fun getCharContent(ignore: Boolean): CharSequence = text
            }
            val task = compiler.getTask(null, f, diag, listOf("-proc:none", "-source", "8", "-target", "8"),
                null, listOf(src)) as JavacTask
            val unit = task.parse().single()
            if (side == "old") {
                // This is an early conservative negative, never authority to rewrite a matched name.
                val targetImport = unit.imports.any { it.qualifiedIdentifier.toString().startsWith("net.minecraft.network.datasync.") }
                val declared = unit.packageName?.toString().orEmpty()
                require(!targetImport && !declared.startsWith("net.minecraft.") && !declared.startsWith("net.minecraftforge.")) {
                    "Mixed target datasync or authored API namespace in old Watcher cohort"
                }
            }
            task.analyze()
            val errors = diag.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            require(errors.isEmpty()) {
                "$side javac attribution rejected the complete Watcher source (first error at line " + errors.first().lineNumber + ")"
            }
            block(Scope(unit, Trees.instance(task)))
        }
    }

    private fun plan(scope: Scope, before: String): Action {
        val (unit, trees) = scope
        val sites = mutableListOf<Site>()
        val inner = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())
        var registrations = 0
        var opaque = false
        var overrideFound = false
        var reenteredInit = false
        var targetFound = false
        fun fail(reason: String): Nothing = throw IllegalArgumentException(reason)
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMethod(node: MethodTree, unused: Unit?) {
                if (node.name.toString() in callbackNames) overrideFound = true
                super.visitMethod(node, unused)
            }
            override fun visitMemberReference(node: MemberReferenceTree, unused: Unit?) {
                if (node.name.contentEquals("entityInit")) reenteredInit = true
                if (node.name.toString() in accepted.keys + accessorName) opaque = true
                super.visitMemberReference(node, unused)
            }
            override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                val m = trees.getElement(currentPath) as? ExecutableElement ?: return
                val o = m.enclosingElement as? TypeElement
                val name = m.simpleName.toString()
                val owner = o?.qualifiedName?.toString()
                if (name == "entityInit") reenteredInit = true
                if (name == "createKey" || owner == manager || owner == "java.lang.Class" ||
                    owner?.startsWith("java.lang.reflect.") == true || owner?.startsWith("java.lang.invoke.") == true) targetFound = true
                if (name == accessorName && node !in inner) opaque = true
                if (owner == watcher && trees.getPath(o) == null) {
                    val to = accepted[name] ?: fail("Unsupported old DataWatcher operation: $name")
                    val select = node.methodSelect as? MemberSelectTree ?: fail("No direct Watcher access chain")
                    val access = select.expression as? MethodInvocationTree ?: fail("Escaped or aliased old Watcher instance")
                    val accessPath = TreePath(TreePath(currentPath, select), access)
                    val accessor = trees.getElement(accessPath) as? ExecutableElement ?: fail("No inherited Entity watcher accessor")
                    val declaring = accessor.enclosingElement as? TypeElement
                    require(declaring?.qualifiedName?.contentEquals(entity) == true && trees.getPath(declaring) == null &&
                        accessor.simpleName.contentEquals(accessorName) && accessor.parameters.isEmpty() &&
                        accessor.returnType.toString() == watcher && access.arguments.isEmpty()) {
                        "Watcher owner or descriptor is not the exact inherited old Entity accessor"
                    }
                    val isSelf = (access.methodSelect is IdentifierTree) ||
                        ((access.methodSelect as? MemberSelectTree)?.expression as? IdentifierTree)?.name?.contentEquals("this") == true
                    val parents = generateSequence(currentPath.parentPath) { it.parentPath }.toList()
                    val actorPath = parents.firstOrNull { it.leaf is ClassTree } ?: fail("No own entity scope")
                    val actor = actorPath.leaf as ClassTree
                    val actorType = trees.getElement(actorPath) as? TypeElement
                    require(isSelf && actorType?.superclass?.toString() == entity &&
                        actorType.modifiers.containsAll(listOf(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL))) {
                        "Open or foreign Watcher receiver; only a private static final direct Entity self is supported"
                    }
                    val fn = parents.firstOrNull { it.leaf is MethodTree }?.leaf as? MethodTree ?: fail("Outside own method scope")
                    val idArg = node.arguments.firstOrNull() ?: fail("Missing watcher slot")
                    val id = oldId(TreePath(currentPath,idArg),trees) ?: fail("Dynamic or non-int old Watcher slot")
                    require(id in 6..31) { "Old slot is outside the stock direct Entity free 6..31 range" }
                    val value = node.arguments.getOrNull(1)
                    if (name != "getWatchableObjectInt") {
                        require(value != null && node.arguments.size == 2 &&
                            trees.getTypeMirror(TreePath(currentPath,value)).kind == TypeKind.INT) {
                            "Different, nullable or unknown value type for the original integer slot"
                        }
                    } else require(node.arguments.size == 1) { "Unexpected old Watcher get descriptor" }
                    if (name == "addObject") {
                        registrations++
                        val statement = currentPath.parentPath.leaf as? ExpressionStatementTree
                        require(fn.name.contentEquals("entityInit") && fn.parameters.isEmpty() &&
                            fn.body?.statements?.size == 1 && fn.body?.statements?.single() === statement) {
                            "Old slot registration is not the single unconditional native entityInit statement"
                        }
                    } else require(!fn.name.contentEquals("entityInit")) { "Old read or update can precede slot registration" }
                    inner.add(access)
                    sites += Site(select,access,idArg,id,name,to,actor,fn)
                } else if (name in accepted && (node.methodSelect as? MemberSelectTree)?.expression?.toString()?.contains(accessorName) == true) {
                    opaque = true
                }
                super.visitMethodInvocation(node, unused)
            }
        }.scan(unit, null)
        require(!targetFound) { "Existing allocator, target layout or reflective access is outside the fixed-slot profile" }
        require(!reenteredInit) { "Authored entityInit invocation or reference can repeat the fixed-slot registration" }
        require(!overrideFound) { "Authored Watcher/DataManager callback override needs separate lifecycle proof" }
        require(!opaque && sites.isNotEmpty() && registrations == 1 && sites.any { it.source == "getWatchableObjectInt" } &&
            sites.any { it.source == "updateObject" }) { "The original fixed-slot registration, get and update are not a closed cohort" }
        val one = sites.first()
        require(sites.all { it.actor === one.actor && it.id == one.id }) { "Multiple owners or fixed IDs are outside the single-slot proof" }

        val edits = mutableListOf<Edit>()
        val srcPos = trees.sourcePositions
        fun change(t: Tree, old: String, replacement: String, suffix: Boolean = false) {
            val end = srcPos.getEndPosition(unit,t).toInt()
            val start = if (suffix) end-old.length else srcPos.getStartPosition(unit,t).toInt()
            require(start>=0 && end>start && end<=before.length && before.substring(start,end)==old) {
                "Watcher's authenticated Java token no longer matches its source span"
            }
            edits += Edit(start,end,old,replacement)
        }
        for (site in sites) {
            change(site.select,site.source,site.target,true)
            change(site.access.methodSelect,accessorName,"getDataManager",true)
            val a=srcPos.getStartPosition(unit,site.slot).toInt()
            val b=srcPos.getEndPosition(unit,site.slot).toInt()
            require(a in before.indices && b in (a+1)..before.length) { "No exact old slot preimage" }
            val token = before.substring(a,b)
            require('/' !in token) { "Cannot replace a constant slot token carrying comments" }
            change(site.slot,token,keyName)
        }
        val firstMember = one.actor.members.firstOrNull {
            srcPos.getStartPosition(unit,it) >= 0 && srcPos.getEndPosition(unit,it) >= 0
        } ?: fail("No explicit own entity member for static key declaration")
        val point=srcPos.getStartPosition(unit,firstMember).toInt()
        require(point in before.indices) { "No canonical own entity insertion point" }
        val nl=if ("\r\n" in before) "\r\n" else "\n"
        val eol=before.lastIndexOf('\n',point-1).let { if(it<0) 0 else it+1 }
        val indent=before.substring(eol,point).takeIf { it.all(Char::isWhitespace) }.orEmpty()
        val declaration="private static final net.minecraft.network.datasync.DataParameter<java.lang.Integer> $keyName = " +
            "net.minecraft.network.datasync.DataSerializers.VARINT.createKey(" + one.id + ");" + nl + indent
        edits += Edit(point,point,"",declaration)
        val ordered=edits.sortedBy { it.start }
        require(ordered.zipWithNext().none { (a,b)-> a.end>b.start }) { "Overlapping Watcher proof spans" }
        val out=ordered.asReversed().fold(before){text,e-> text.replaceRange(e.start,e.end,e.after)}
        return Action(out,one.id,sites.size)
    }

    private fun verify(scope: Scope, planned: Action) {
        val (unit,trees)=scope
        var native=0
        var serializer=0
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMethodInvocation(node: MethodInvocationTree,unused: Unit?) {
                val e=trees.getElement(currentPath) as? ExecutableElement
                val owner=e?.enclosingElement as? TypeElement
                val method=e?.simpleName?.toString()
                val first=node.arguments.firstOrNull()
                if (first?.toString()==keyName) {
                    require(owner?.qualifiedName?.contentEquals(manager)==true && trees.getPath(owner)==null &&
                        method in accepted.values) { "Target rewrite did not bind the exact native data manager" }
                    val t=trees.getTypeMirror(TreePath(currentPath,first)).toString()
                    require(t=="net.minecraft.network.datasync.DataParameter<java.lang.Integer>") { "Target Watcher key is not native Integer DataParameter" }
                    native++
                }
                if (method=="createKey") {
                    require(owner?.qualifiedName?.contentEquals("net.minecraft.network.datasync.DataSerializer")==true &&
                        trees.getPath(owner)==null && (first as? LiteralTree)?.value==planned.slot) {
                        "Target did not retain the original slot through the native serializer"
                    }
                    val select=node.methodSelect as? MemberSelectTree ?: error("No bound serializer selector")
                    val field=trees.getElement(TreePath(TreePath(currentPath,select),select.expression)) as? VariableElement
                    require(field?.simpleName?.contentEquals("VARINT")==true &&
                        field.enclosingElement.toString()=="net.minecraft.network.datasync.DataSerializers" &&
                        trees.getPath(field.enclosingElement)==null) { "Target is not the pinned native integer serializer" }
                    serializer++
                }
                super.visitMethodInvocation(node,unused)
            }
        }.scan(unit,null)
        require(native==planned.calls && serializer==1) { "Staged source is not one complete fixed-slot native cohort" }
    }

    private fun oldId(path: TreePath, trees: Trees): Int? = when(val t=path.leaf) {
        is LiteralTree -> t.value as? Int
        is ParenthesizedTree -> oldId(TreePath(path,t.expression),trees)
        else -> (trees.getElement(path) as? VariableElement)?.constantValue as? Int
    }

    private const val keyName="MODPORTER_FIXED_OLD_WATCHER_INT"
    private const val entity="net.minecraft.entity.Entity"
    private const val watcher="net.minecraft.entity.DataWatcher"
    private const val manager="net.minecraft.network.datasync.EntityDataManager"
    private const val accessorName="getDataWatcher"
    private val callbackNames=setOf("onDataWatcherUpdate","notifyDataManagerChange")
    private val accepted=mapOf("addObject" to "register","getWatchableObjectInt" to "get","updateObject" to "set")
}
